package me.rerere.rikkahub.data.plugin

import kotlinx.serialization.encodeToString
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.sanitizeMcpServerName
import me.rerere.rikkahub.data.ai.mcp.serverUrl
import me.rerere.rikkahub.data.ai.mcp.uniqueMcpServerName
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.recommend.DshArchiveResult
import me.rerere.rikkahub.data.recommend.extractDshArchive
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File

/** 一次 DSH 兼容导入的结果；UI 与工具都用它讲清楚「到底装了什么、没装什么」。 */
data class DshInstallReport(
    val success: Boolean,
    val title: String,
    val message: String,
    val pluginId: String? = null,
    val pluginName: String? = null,
    val skillNames: List<String> = emptyList(),
    val mcpNames: List<String> = emptyList(),
    val steps: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val unsupported: List<String> = emptyList(),
) {
    fun summaryText(): String = buildString {
        append(message)
        if (skillNames.isNotEmpty()) append("\n技能：").append(skillNames.joinToString("、"))
        if (mcpNames.isNotEmpty()) append("\nMCP：").append(mcpNames.joinToString("、"))
        if (pluginName != null) append("\n提示词插件：").append(pluginName)
        if (unsupported.isNotEmpty()) {
            append("\n不支持（未执行）：")
            append(unsupported.joinToString("；"))
        }
    }
}

/**
 * DSH 包导入器：把 [DshBundle] 的声明式内容落到 Air-Ko 的三个真实存储：
 * - 技能 → [SkillManager] 的 `filesDir/skills/<name>/SKILL.md`（并对全部助手启用）
 * - MCP（仅 streamable-http / http(s)）→ `Settings.mcpServers`（启用，并加入所有助手的 mcpServers）
 * - 指令/commands/prompts → [PluginManager] 的提示词插件（自动启用，进入系统提示词）
 *
 * 不执行任何 JS。Host/Client 代码、stdio MCP 会进入报告的 `unsupported`。
 */
class DshBundleInstaller(
    private val pluginManager: PluginManager,
    private val skillManager: SkillManager,
    private val settingsStore: SettingsStore,
) {
    companion object {
        private const val TAG = "DshBundleInstaller"
        private const val MAX_BYTES = 24 * 1024 * 1024
    }

    /** 安装 zip / npm tgz 插件包。压缩包解压限制由 DshArchive 的 zip-bomb 防护负责。 */
    suspend fun installArchive(bytes: ByteArray, sourceLabel: String = "archive"): DshInstallReport {
        if (bytes.size > MAX_BYTES) {
            return DshInstallReport(false, sourceLabel, "文件过大（>24 MB），已拒绝导入")
        }
        val archive = extractDshArchive(bytes)
        return when (archive) {
            is DshArchiveResult.Failure -> DshInstallReport(false, sourceLabel, archive.message)
            is DshArchiveResult.Success -> installFiles(archive.files, sourceLabel)
        }
    }

    suspend fun installFiles(files: Map<String, ByteArray>, sourceLabel: String = "files"): DshInstallReport {
        val bundle = DshBundleParser.parse(files)
        return installBundle(bundle, sourceLabel)
    }

    /**
     * 导入单个文本文件：`.md` → 技能；prompt pack `.json` → 提示词插件。
     * 二进制压缩包请直接调 [installArchive]（本方法无法承载原始字节）。
     */
    suspend fun installTextDocument(text: String, fileName: String): DshInstallReport {
        val source = fileName.take(200)
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".zip") || lower.endsWith(".tgz") || lower.endsWith(".tar.gz") || lower.endsWith(".gz") ->
                DshInstallReport(false, source, "压缩包需要以二进制读取；请用「导入 DSH 包」入口选择 zip/tgz 文件")
            lower.endsWith(".md") || lower.endsWith(".markdown") -> installSingleSkill(text, source)
            lower.endsWith(".json") -> installPromptPackJson(text, source)
            DshCompat.guessKind(fileName, text) == "markdown" -> installSingleSkill(text, source)
            else -> installPromptPackJson(text, source)
        }
    }

    /** 单个 SKILL.md：规范化 frontmatter 后写入技能目录，并对全部助手启用。 */
    suspend fun installSingleSkill(text: String, sourceName: String = "SKILL.md"): DshInstallReport {
        return try {
            val pack = DshCompat.parseSkillMarkdown(text, sourceName).getOrElse { error ->
                return DshInstallReport(false, sourceName, "SKILL.md 解析失败：${error.message}")
            }
            if (pack.name.isBlank() || pack.description.isBlank()) {
                return DshInstallReport(false, pack.name, "SKILL.md 需要 name 与 description")
            }
            // 技能目录名 == frontmatter name，删除/启用/查找才能对得上。
            // DSH 本身要求 kebab-case；文件名回退出来的不规范名字统一规范化。
            val skillName = if (DshCompat.isDshSkillName(pack.name)) {
                pack.name
            } else {
                DshCompat.normalizeSkillName(pack.name, "dsh-skill")
            }
            val dirName = skillName
            val frontmatter = buildMap<String, Any?> {
                put("name", skillName)
                put("description", pack.description)
                pack.whenToUse?.let { put("whenToUse", it) }
            }
            val composed = SkillFrontmatterParser.compose(frontmatter, pack.prompt)
            val saved = skillManager.saveSkillFileBytesAtomically(
                dirName,
                mapOf("SKILL.md" to composed.toByteArray(Charsets.UTF_8)),
            )
            if (!saved) {
                return DshInstallReport(false, skillName, "技能写入失败（目录不可写或名字冲突）")
            }
            enableSkillsForAllAssistants(listOf(skillName))
            DshInstallReport(
                success = true,
                title = skillName,
                message = "已导入 DSH 技能「$skillName」并对全部助手启用",
                skillNames = listOf(skillName),
                steps = listOf("SKILL.md → 技能目录 $dirName", "已对全部助手启用"),
                warnings = if (skillName == pack.name) emptyList() else listOf("技能名「${pack.name}」不是 kebab-case，已规范化为「$skillName」"),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "installSingleSkill failed", e)
            DshInstallReport(false, sourceName, "技能导入失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** prompt pack JSON（Air-Ko 扩展）→ 提示词插件并自动启用。 */
    suspend fun installPromptPackJson(text: String, sourceName: String = "plugin.json"): DshInstallReport {
        return try {
            val pack = DshCompat.parsePromptPackJson(text, sourceName).getOrElse { error ->
                return DshInstallReport(
                    success = false,
                    title = sourceName,
                    message = "无法作为提示词包导入：${error.message}。DSH 的 Cordis/JS 插件不能在 Android 运行；请导入包含 SKILL.md 或 MCP 声明的完整包（zip/tgz）",
                )
            }
            val json = DshCompat.toAirKoPluginJson(pack)
            val installed = pluginManager.installFromJson(json).getOrElse { error ->
                return DshInstallReport(false, pack.name, "插件写入失败：${error.message}")
            }
            DshInstallReport(
                success = true,
                title = installed.manifest.name,
                message = "已导入提示词插件「${installed.manifest.name}」并自动启用",
                pluginId = installed.manifest.id,
                pluginName = installed.manifest.name,
                steps = listOf("prompt pack → plugin ${installed.manifest.id}", "已启用，将注入系统提示词"),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "installPromptPackJson failed", e)
            DshInstallReport(false, sourceName, "导入失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 执行 [DshInstallPlan]：技能、MCP、提示词插件依次落盘并启用。 */
    suspend fun installBundle(bundle: DshBundle, sourceLabel: String = "bundle"): DshInstallReport =
        withContext(Dispatchers.IO) {
            val plan = DshBundleParser.plan(bundle, sourceLabel)
            val steps = mutableListOf<String>()
            val warnings = plan.warnings.toMutableList()
            val installedSkills = mutableListOf<String>()
            val installedMcp = mutableListOf<String>()

            // 1) skills
            plan.skills.forEach { skill ->
                val saved = runCatching {
                    skillManager.saveSkillFileBytesAtomically(skill.name, skill.files)
                }.getOrElse { error ->
                    Log.w(TAG, "save skill ${skill.name} failed", error)
                    false
                }
                if (saved) {
                    installedSkills += skill.name
                    steps += "技能「${skill.name}」已写入（${skill.files.size} 个文件）"
                } else {
                    warnings += "技能「${skill.name}」写入失败，已跳过"
                }
            }
            if (installedSkills.isNotEmpty()) {
                enableSkillsForAllAssistants(installedSkills)
                steps += "已对全部助手启用技能：${installedSkills.joinToString("、")}"
            }

            // 2) MCP servers (streamable-http / sse only)
            plan.mcpServers.forEach { spec ->
                val result = runCatching { installMcp(spec) }
                result.fold(
                    onSuccess = { name ->
                        if (name != null) {
                            installedMcp += name
                            steps += "MCP server「$name」已写入设置并启用（${spec.transport.displayName} → ${spec.url}）"
                        }
                    },
                    onFailure = { error ->
                        Log.w(TAG, "install MCP ${spec.serverName} failed", error)
                        warnings += "MCP server「${spec.serverName}」写入失败：${error.message ?: error.javaClass.simpleName}"
                    },
                )
            }
            plan.skippedMcp.forEach { mcp ->
                steps += "跳过 MCP server「${mcp.serverName}」（${mcp.transport.displayName}）"
            }

            // 3) prompt plugin from INSTRUCTIONS/commands (when present)
            var pluginId: String? = null
            var pluginName: String? = null
            val promptText = plan.prompt
            if (promptText != null) {
                val manifest = PluginManifest(
                    id = plan.pluginId,
                    name = plan.title,
                    version = plan.version,
                    description = plan.description,
                    author = plan.author,
                    homepage = plan.homepage,
                    prompt = promptText,
                    kind = if (bundle.hasHostCode || bundle.hasClientCode) "dsh-bundle" else "dsh-prompt",
                    source = sourceLabel.take(512),
                    sourceUrl = bundle.homepage.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty(),
                    tags = listOf("dsh", if (bundle.hasHostCode || bundle.hasClientCode) "bundle" else "prompt"),
                    skills = installedSkills,
                    commands = bundle.commands.map { it.name }.take(64),
                    mcpServers = installedMcp,
                    license = plan.license,
                    importedAt = System.currentTimeMillis(),
                )
                val install = pluginManager.installFromJson(JsonInstant.encodeToString(PluginManifest.serializer(), manifest))
                install.fold(
                    onSuccess = { installed ->
                        pluginId = installed.manifest.id
                        pluginName = installed.manifest.name
                        steps += "提示词插件「${installed.manifest.name}」已安装并启用（id=${installed.manifest.id}）"
                    },
                    onFailure = { error ->
                        warnings += "提示词插件写入失败：${error.message ?: error.javaClass.simpleName}"
                    },
                )
            }

            val installed = installedSkills.isNotEmpty() || installedMcp.isNotEmpty() || pluginId != null
            val unsupported = plan.unsupported
            if (!installed) {
                DshInstallReport(
                    success = false,
                    title = plan.title,
                    message = if (unsupported.isNotEmpty()) {
                        "这个 DSH 包只有 Android 无法执行的部分：${unsupported.joinToString("；")}。" +
                            "没有可导入的 SKILL.md、指令文件或 HTTP MCP server。"
                    } else {
                        "这个 DSH 包没有可导入的 SKILL.md、指令文件或 MCP 声明。"
                    },
                    steps = steps,
                    warnings = warnings.distinct(),
                    unsupported = unsupported,
                )
            } else {
                val parts = buildList {
                    if (installedSkills.isNotEmpty()) add("技能 ${installedSkills.size} 个")
                    if (installedMcp.isNotEmpty()) add("MCP ${installedMcp.size} 个")
                    if (pluginId != null) add("提示词插件 1 个")
                }
                DshInstallReport(
                    success = true,
                    title = plan.title,
                    message = "已导入「${plan.title}」：${parts.joinToString("、")}，均已启用。" +
                        "Host/JS 代码不会在 Android 上运行。",
                    pluginId = pluginId,
                    pluginName = pluginName,
                    skillNames = installedSkills,
                    mcpNames = installedMcp,
                    steps = steps,
                    warnings = warnings.distinct(),
                    unsupported = unsupported,
                )
            }
        }

    private suspend fun enableSkillsForAllAssistants(names: List<String>) {
        if (names.isEmpty()) return
        settingsStore.update { settings ->
            var changed = false
            val assistants = settings.assistants.map { assistant ->
                val missing = names.filterNot { it in assistant.enabledSkills }
                if (missing.isEmpty()) assistant else {
                    changed = true
                    assistant.copy(enabledSkills = assistant.enabledSkills + missing)
                }
            }
            if (changed) settings.copy(assistants = assistants) else settings
        }
    }

    /**
     * 把 DSH MCP 行写进 Air-Ko 的 `Settings.mcpServers` 并启用。
     * 和推荐商店安装器同款去重：同 URL 或同名复用旧 id（保留已抓到的 tools / oauth）。
     * @return 最终 server 名；写不进去返回 null。
     */
    private suspend fun installMcp(spec: DshMcpSpec): String? {
        val url = spec.url.trim()
        if (!(url.startsWith("http://") || url.startsWith("https://"))) return null
        val requestedName = spec.serverName.ifBlank { spec.rowId }.ifBlank { "dshmcp" }
        val baseName = sanitizeMcpServerName(requestedName, fallback = spec.rowId.ifBlank { "dshmcp" })
        val currentServers = settingsStore.settingsFlow.value.mcpServers
        val existingByUrl = currentServers.firstOrNull { it.serverUrl == url }
        val existingByName = currentServers.firstOrNull { it.commonOptions.name == baseName }
        val existing = existingByUrl ?: existingByName
        val finalName = when {
            existingByUrl != null && existingByUrl.commonOptions.name.isNotBlank() -> existingByUrl.commonOptions.name
            existingByName != null -> baseName
            else -> uniqueMcpServerName(baseName, currentServers.map { it.commonOptions.name }.toSet())
        }
        val existingOptions = existing?.commonOptions
        val commonOptions = McpCommonOptions(
            enable = true,
            name = finalName,
            headers = spec.headers.ifEmpty { existingOptions?.headers.orEmpty() },
            tools = existingOptions?.tools.orEmpty(),
            oauth = existingOptions?.oauth,
        )
        val config = when (spec.transport) {
            DshMcpTransport.SSE -> McpServerConfig.SseTransportServer(commonOptions = commonOptions, url = url)
            else -> McpServerConfig.StreamableHTTPServer(commonOptions = commonOptions, url = url)
        }
        val finalConfig = existing?.let { config.clone(id = it.id) } ?: config
        settingsStore.update { settings ->
            val servers = if (existing != null) {
                settings.mcpServers.map { if (it.id == existing.id) finalConfig else it }
            } else {
                settings.mcpServers + finalConfig
            }
            val assistants = settings.assistants.map { assistant ->
                if (finalConfig.id in assistant.mcpServers) assistant
                else assistant.copy(mcpServers = assistant.mcpServers + finalConfig.id)
            }
            settings.copy(mcpServers = servers, assistants = assistants)
        }
        return finalName
    }

    /**
     * 从推荐商店的 DSH 包文件（已下载的 npm tgz / zip）走同一套导入器。
     * 留给以后将商店安装统一到声明式导入时使用；当前 RecommendInstaller 仍保留自己的流程。
     */
    suspend fun installLocalFile(file: File, sourceLabel: String = file.name): DshInstallReport {
        val bytes = withContext(Dispatchers.IO) { file.readBytes() }
        return installArchive(bytes, sourceLabel)
    }
}
