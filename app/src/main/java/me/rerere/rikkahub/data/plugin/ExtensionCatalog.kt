package me.rerere.rikkahub.data.plugin

import kotlinx.serialization.encodeToString
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.serverUrl
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.utils.JsonInstant

/**
 * 统一扩展模型：插件 / 技能 / MCP 三种「能改变模型能力」的安装项，用同一套字段展示与开关。
 *
 * 三者底层存储不同，这是事实，不强行抹平：
 * - 插件：`filesDir/plugins/<id>.json` + `Settings.enabledPluginIds`（全局开关，控制提示词注入）
 * - 技能：`filesDir/skills/<name>/SKILL.md` + 每个 `Assistant.enabledSkills`（按助手启用，
 *   通过 `use_skill` 工具按需加载正文）
 * - MCP：`Settings.mcpServers`（全局 `commonOptions.enable`）+ 每个 `Assistant.mcpServers`
 *
 * 统一层把「任一助手已启用」显示为技能/MCP 的开启状态；在统一页面里切换时，会同步到全部助手，
 * 避免用户在一个地方打开却因为当前助手没勾选而不生效。单独的技能/MCP 页面仍保留按助手控制。
 */
enum class ExtensionKind(val wire: String) {
    PLUGIN("plugin"),
    SKILL("skill"),
    MCP("mcp"),
}

data class ExtensionItem(
    val key: String,
    val kind: ExtensionKind,
    /** 同类内标识：插件 id / 技能 name / MCP uuid 字符串 */
    val id: String,
    val name: String,
    val summary: String,
    val description: String = "",
    val version: String = "",
    val author: String = "",
    val enabled: Boolean,
    val origin: String = "",
    val sourceUrl: String = "",
    val homepage: String = "",
    val endpoint: String = "",
    val tags: List<String> = emptyList(),
    val capabilities: List<String> = emptyList(),
    /** 插件：注入的提示词正文；技能：SKILL.md 去 frontmatter 正文；MCP：原始 JSON 配置 */
    val prompt: String = "",
    val body: String = "",
    /** 详情页「原始文件」：插件原始 JSON / 技能 SKILL.md 全文 / MCP 配置 JSON */
    val raw: String = "",
    val files: List<String> = emptyList(),
    val bundledSkills: List<String> = emptyList(),
    val bundledMcpServers: List<String> = emptyList(),
    val bundledCommands: List<String> = emptyList(),
)

/** 技能在统一模型里视为「已启用」：任一助手启用了它。 */
fun Settings.enabledSkillNamesUnion(): Set<String> =
    assistants.flatMapTo(LinkedHashSet()) { it.enabledSkills }

private val prettyJson = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }

/**
 * 纯函数构建统一目录。文件读取通过回调注入，便于单测。
 */
fun buildExtensionCatalog(
    plugins: List<InstalledPlugin>,
    skills: List<SkillMetadata>,
    settings: Settings,
    rawPlugin: (String) -> String? = { null },
    rawSkill: (String) -> String? = { null },
    skillFiles: (SkillMetadata) -> List<String> = { emptyList() },
): List<ExtensionItem> {
    val enabledSkills = settings.enabledSkillNamesUnion()
    val items = mutableListOf<ExtensionItem>()

    plugins.forEach { installed ->
        val manifest = installed.manifest
        val capabilities = buildList {
            if (manifest.prompt.isNotBlank()) add("系统提示词")
            manifest.skills.forEach { add("技能：$it") }
            manifest.mcpServers.forEach { add("MCP：$it") }
            if (manifest.commands.isNotEmpty()) add("指令片段：${manifest.commands.size}")
        }
        items += ExtensionItem(
            key = "plugin:${manifest.id}",
            kind = ExtensionKind.PLUGIN,
            id = manifest.id,
            name = manifest.name,
            summary = manifest.description.ifBlank { manifest.prompt.lineSequence().firstOrNull()?.take(80).orEmpty() },
            description = manifest.description,
            version = manifest.version,
            author = manifest.author,
            enabled = installed.enabled,
            origin = manifest.source.ifBlank {
                when (manifest.kind) {
                    "prompt" -> "本地安装"
                    "skill-bridge" -> "技能转换"
                    else -> manifest.kind
                }
            },
            sourceUrl = manifest.sourceUrl.ifBlank { manifest.homepage },
            homepage = manifest.homepage,
            tags = manifest.tags,
            capabilities = capabilities,
            prompt = manifest.prompt,
            raw = rawPlugin(manifest.id).orEmpty(),
            files = listOf("plugins/${manifest.id}.json"),
            bundledSkills = manifest.skills,
            bundledMcpServers = manifest.mcpServers,
            bundledCommands = manifest.commands,
        )
    }

    skills.forEach { skill ->
        val raw = rawSkill(skill.name).orEmpty()
        val body = if (raw.isNotBlank()) SkillFrontmatterParser.extractBody(raw).trim() else ""
        items += ExtensionItem(
            key = "skill:${skill.name}",
            kind = ExtensionKind.SKILL,
            id = skill.name,
            name = skill.name,
            summary = skill.description,
            description = skill.compatibility.orEmpty(),
            enabled = skill.name in enabledSkills,
            origin = if (skill.builtin) "内置技能" else "本地技能",
            tags = buildList { add(if (skill.builtin) "builtin" else "local"); skill.compatibility?.takeIf { it.isNotBlank() }?.let { add(it) } },
            capabilities = listOf("按需技能指令（use_skill）"),
            body = body,
            raw = raw,
            files = skillFiles(skill).ifEmpty { listOf("skills/${skill.name}/SKILL.md") },
            bundledSkills = emptyList(),
        )
    }

    settings.mcpServers.forEach { config ->
        val options = config.commonOptions
        // 详情页的「原始配置」可能被截图/分享：headers 与 OAuth token 一律脱敏后再展示。
        val safeConfig = when (config) {
            is McpServerConfig.SseTransportServer -> config.copy(
                commonOptions = options.copy(
                    headers = options.headers.map { (key, _) -> key to "***" },
                    oauth = options.oauth?.redacted(),
                )
            )

            is McpServerConfig.StreamableHTTPServer -> config.copy(
                commonOptions = options.copy(
                    headers = options.headers.map { (key, _) -> key to "***" },
                    oauth = options.oauth?.redacted(),
                )
            )
        }
        val raw = runCatching { prettyJson.encodeToString(McpServerConfig.serializer(), safeConfig) }.getOrElse { "" }
        val transport = when (config) {
            is McpServerConfig.SseTransportServer -> "SSE"
            is McpServerConfig.StreamableHTTPServer -> "Streamable HTTP"
        }
        items += ExtensionItem(
            key = "mcp:${config.id}",
            kind = ExtensionKind.MCP,
            id = config.id.toString(),
            name = options.name.ifBlank { "MCP server" },
            summary = buildString {
                append(transport)
                append(" · ")
                append(config.serverUrl)
                append(" · 工具 ${options.tools.count { it.enable }} 个")
            },
            description = "MCP server（${config.serverUrl}）",
            enabled = options.enable,
            origin = "MCP 服务器",
            endpoint = config.serverUrl,
            tags = listOf(transport),
            capabilities = listOf("MCP 工具（${options.tools.count { it.enable }} 个）"),
            body = raw,
            raw = raw,
            files = listOf("settings.mcpServers[${config.id}]"),
        )
    }

    return items.sortedWith(
        compareBy<ExtensionItem> { it.kind.ordinal }
            .thenBy { it.name.lowercase() }
    )
}

/** 详情展示用：OAuth 密钥与 token 不进入「原始配置」文本。 */
private fun me.rerere.rikkahub.data.ai.mcp.McpOAuthState.redacted() = copy(
    clientSecret = clientSecret?.let { "***" },
    accessToken = accessToken?.let { "***" },
    refreshToken = refreshToken?.let { "***" },
)

/** 把 Air-Ko 技能转换为一个提示词插件（共享启用/列表，也能在插件页关闭）。 */
fun buildSkillBridgeManifest(
    skillName: String,
    description: String,
    rawSkillMd: String,
    importedAt: Long = System.currentTimeMillis(),
): PluginManifest {
    val body = SkillFrontmatterParser.extractBody(rawSkillMd).trim()
    val prompt = buildString {
        appendLine("## Skill: $skillName")
        if (description.isNotBlank()) {
            appendLine(description)
            appendLine()
        }
        append(body)
    }.trim()
    val slug = DshCompat.normalizeSkillName(skillName, "skill").take(36)
    val hash = MessageDigest.getInstance("SHA-256")
        .digest(skillName.toByteArray())
        .take(4)
        .joinToString("") { "%02x".format(it) }
    return PluginManifest(
        id = "skill-$slug-$hash".take(64),
        name = skillName.take(120),
        version = "1.0.0",
        description = description.take(1000),
        author = "Air-Ko skill bridge",
        prompt = prompt,
        kind = "skill-bridge",
        source = "skill:$skillName".take(512),
        tags = listOf("skill", "converted"),
        skills = listOf(skillName),
        importedAt = importedAt,
    )
}
