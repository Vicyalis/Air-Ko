package me.rerere.rikkahub.data.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import java.security.MessageDigest

/**
 * DSH (DeepSeek Harness) 兼容层：只导入**声明式**内容，不执行任何 JS。
 *
 * 对照 DSH 0.3.0-rc.2 的真实实现（`@deepseek-ai/dsh-skill-filesystem`、
 * `@deepseek-ai/dsh-desktop` / `@deepseek-ai/dsh` 的 bundle 规范）：
 *
 * - **SKILL.md**：真实 DSH 技能格式。YAML frontmatter 必填 `name`（kebab-case）与
 *   `description`，可选 `whenToUse`、`disable-model-invocation`、`user-invocable`；
 *   正文是 Markdown，可带同目录脚本/参考文件。Air-Ko 作为技能导入（技能页可启用）。
 * - **DSH plugin bundle**：npm 包（`package.json` 的 `dsh.bundle.patch` 指向
 *   `cordis.patch.yml`）；Host 代码是 ESM Cordis 插件（`index.js` / `apply(ctx, config)`），
 *   Client 代码是 React 注入（`dsh.client`）。**这两类 JS 都无法在 Android 上执行。**
 *   能转换的是包里**声明式**的部分：`SKILL.md`、`commands/<name>.md` / `prompts/<name>.md`、
 *   `INSTRUCTIONS.md` / `FOR-AI.md`，以及 `cordis.patch.yml` 里
 *   `@deepseek-ai/dsh-mcp-client` 行的 `streamable-http` MCP 配置。
 * - **prompt pack JSON**：不是 DSH 原生格式，是 Air-Ko 早期兼容扩展
 *   （`{name, description, prompt|instructions|systemPrompt}`），继续保留。
 *
 * 具体解析见 [DshBundleParser]；安装见 [DshBundleInstaller]。
 */
object DshCompat {
    data class SkillPack(
        val name: String,
        val description: String,
        val prompt: String,
        val source: String,
        val whenToUse: String? = null,
        val rawFrontmatter: Map<String, Any?> = emptyMap(),
    )

    /** DSH 本地技能 provider 的名字约束：`^[a-z0-9]+(?:-[a-z0-9]+)*$`。 */
    private val DSH_SKILL_NAME = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")

    fun isDshSkillName(name: String): Boolean = DSH_SKILL_NAME.matches(name)

    /**
     * 把任意名字规范成 DSH / Air-Ko 都安全的小写短横线标识。
     * 用于导入非规范命名的技能与生成插件 id；结果为空时返回 fallback。
     */
    fun normalizeSkillName(raw: String, fallback: String = "skill"): String {
        val slug = raw.trim().lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(48)
        return slug.ifBlank { fallback }
    }

    /**
     * 解析 DSH 风格 SKILL.md：YAML frontmatter（name / description / whenToUse）
     * + Markdown 正文。frontmatter 由与技能系统相同的 SnakeYAML 解析，支持多行和引号。
     * 没有 frontmatter 时退回文件名作为名字（兼容旧版导入）。
     */
    fun parseSkillMarkdown(text: String, fileName: String = "SKILL.md"): Result<SkillPack> = runCatching {
        val normalized = text.removePrefix("\uFEFF").replace("\r\n", "\n")
        val frontmatter = SkillFrontmatterParser.parse(normalized)
        val rawName = frontmatter["name"]?.trim()
        val name = rawName?.takeIf { it.isNotBlank() }
            ?: fileName.substringBeforeLast('.').ifBlank { "DSH Skill" }
        val description = frontmatter["description"]?.trim().orEmpty()
        val whenToUse = frontmatter["whenToUse"]?.trim()?.takeIf { it.isNotBlank() }
        val body = SkillFrontmatterParser.extractBody(normalized).trim()
        if (body.isBlank()) error("empty SKILL.md body")
        SkillPack(
            name = name,
            description = description.ifBlank { "Imported from DSH SKILL.md" },
            prompt = body,
            source = fileName,
            whenToUse = whenToUse,
            rawFrontmatter = frontmatter.toMap(),
        )
    }

    /**
     * 解析 prompt pack JSON（Air-Ko 扩展，不是 DSH 原生格式）。
     * 支持 prompt/instructions/systemPrompt/system_prompt/content 与 skills[{name,prompt}] 列表。
     * 只有 Cordis/JS 入口、没有任何提示词字段的 DSH 插件包会被明确拒绝，避免假装能跑。
     */
    fun parsePromptPackJson(text: String, fileName: String = "plugin.json"): Result<SkillPack> = runCatching {
        val obj = Json.parseToJsonElement(text.removePrefix("\uFEFF")).jsonObject
        val name = (obj.string("name") ?: obj.string("title") ?: obj.string("id") ?: fileName.substringBeforeLast('.')).trim().ifBlank { "DSH Plugin" }
        val description = obj.string("description") ?: obj.string("summary") ?: ""
        val prompt = obj.string("prompt")
            ?: obj.string("instructions")
            ?: obj.string("systemPrompt")
            ?: obj.string("system_prompt")
            ?: obj.string("content")
            ?: extractFromManifest(obj)
            ?: error("no prompt/instructions field found; a DSH Host plugin cannot be imported as prompt-only code")
        if (prompt.isBlank()) error("empty prompt")
        SkillPack(name = name, description = description, prompt = prompt.trim(), source = fileName)
    }

    /** Some skill-pack JSONs carry { "skills": [{ name, prompt }] }; flatten conservatively. */
    private fun extractFromManifest(obj: JsonObject): String? {
        val skills = obj["skills"] ?: obj["prompts"] ?: return null
        val arr = runCatching { skills.jsonArray }.getOrNull() ?: return null
        val text = arr.joinToString("\n\n") { el ->
            val o = runCatching { el.jsonObject }.getOrNull() ?: return@joinToString ""
            listOfNotNull(o.string("name")?.let { "## $it" }, o.string("prompt") ?: o.string("instructions") ?: o.string("content")).joinToString("\n")
        }.trim()
        return text.ifBlank { null }
    }

    private fun JsonObject.string(key: String): String? =
        runCatching { this[key]?.let { if (it is JsonPrimitive) it.contentOrNull else null } }.getOrNull()
            ?: runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    /** 转成 Air-Ko 提示词插件清单 JSON。 */
    fun toAirKoPluginJson(pack: SkillPack, idOverride: String? = null): String {
        val id = idOverride?.takeIf { Regex("^[A-Za-z0-9_-]{1,64}$").matches(it) } ?: stableId(pack)
        val prompt = buildString {
            appendLine("## ${pack.name}（来自 DSH 兼容导入：${pack.source}）")
            if (pack.description.isNotBlank()) appendLine(pack.description)
            pack.whenToUse?.let { appendLine("When to use: $it") }
            appendLine()
            append(pack.prompt)
        }
        return buildJsonObject {
            put("id", id)
            put("name", pack.name.take(120))
            put("version", "1.0.0-dsh")
            put("description", pack.description.take(1000))
            put("author", "DSH import")
            put("prompt", prompt)
            put("kind", "dsh-skill")
            put("source", pack.source.take(512))
            put("tags", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("dsh")) })
            put("importedAt", System.currentTimeMillis())
        }.toString()
    }

    fun stableId(pack: SkillPack): String {
        val slug = pack.name.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').take(32).ifBlank { "skill" }
        val hash = MessageDigest.getInstance("SHA-256").digest(pack.source.toByteArray()).take(3).joinToString("") { "%02x".format(it) }
        return "dsh-$slug-$hash".take(64)
    }

    /** 生成稳定的 DSH bundle 插件 id：`dsh-<slug>-<8位hash>`。 */
    fun stableBundleId(packageName: String, version: String, source: String): String {
        val slug = normalizeSkillName(packageName.substringAfterLast('/').ifBlank { packageName })
            .take(36)
            .ifBlank { "bundle" }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("$packageName@$version|$source".toByteArray())
            .take(4)
            .joinToString("") { "%02x".format(it) }
        return "dsh-$slug-$hash".take(64)
    }

    fun guessKind(fileName: String, text: String): String {
        val lower = fileName.lowercase()
        if (lower.endsWith(".md") || lower.endsWith(".markdown")) return "markdown"
        val trimmed = text.trimStart().removePrefix("\uFEFF")
        if (trimmed.startsWith("---")) return "markdown"
        return "json"
    }

    // ---------------------------------------------------------------------------------------
    // 兼容矩阵（页面展示与文档共用，按 DSH 真实实现分层）
    // ---------------------------------------------------------------------------------------

    enum class Level { SUPPORTED, CONVERTED, UNSUPPORTED }

    data class CompatRow(
        val id: String,
        val title: String,
        val dshFormat: String,
        val airKoBehavior: String,
        val level: Level,
    )

    /**
     * 与当前 DSH 0.3.0-rc.2 安装实现核对过的兼容矩阵。
     * 「CONVERTED」= 只提取可声明的部分，不执行原 JS；「UNSUPPORTED」= 不做假兼容。
     */
    val compatMatrix: List<CompatRow> = listOf(
        CompatRow(
            id = "skill-md",
            title = "DSH SKILL.md 技能",
            dshFormat = "SKILL.md（YAML frontmatter: name/description[/whenToUse] + Markdown 正文，目录可带附属文件）",
            airKoBehavior = "完整导入为 Air-Ko 技能（保留附属文件，安全落盘），默认对全部助手启用；不使用 DSH 的 disable-model-invocation/user-invocable 策略（Air-Ko 以启用开关为准）",
            level = Level.SUPPORTED,
        ),
        CompatRow(
            id = "bundle-prompt",
            title = "DSH bundle 的声明式指令",
            dshFormat = "package.json → dsh.bundle.patch → cordis.patch.yml；包内 INSTRUCTIONS.md / FOR-AI.md / AGENTS.md / PROMPT.md、commands/*.md、prompts/*.md",
            airKoBehavior = "拼成一个 Air-Ko 提示词插件并启用，注入系统提示词；commands/*.md 只作为提示词片段，不会变成 /斜杠命令",
            level = Level.CONVERTED,
        ),
        CompatRow(
            id = "bundle-mcp",
            title = "DSH bundle 声明的 MCP server",
            dshFormat = "cordis.patch.yml 中 name: '@deepseek-ai/dsh-mcp-client'，config: {serverName, transport: streamable-http, url, headers}",
            airKoBehavior = "streamable-http 导入为 Air-Ko MCP server（写入设置并对全部助手启用）；stdio 需要 Node/本机进程，Android 端不支持，只展示不安装",
            level = Level.CONVERTED,
        ),
        CompatRow(
            id = "host-js",
            title = "Cordis Host 插件（JS/ESM）",
            dshFormat = "package.json exports + index.js（export function apply(ctx, config) 或默认导出 Service 类）+ cordis.patch.yml 行",
            airKoBehavior = "不执行。Android 没有 Node/Cordis 运行时；只读取包内声明式文件，Host 代码部分在详情中明确标为不可用",
            level = Level.UNSUPPORTED,
        ),
        CompatRow(
            id = "client-ui",
            title = "DSH Client UI 插件（React/Cordis slots）",
            dshFormat = "dsh.client 入口 + client.js，注册 React slot/plugin",
            airKoBehavior = "不加载。Air-Ko 是原生 Compose UI，无法渲染 DSH Web 客户端插槽",
            level = Level.UNSUPPORTED,
        ),
        CompatRow(
            id = "js-tools",
            title = "DSH 工具/命令的 JS 注册",
            dshFormat = "ctx.tools.register(...)、ctx.commands.register(...) 等运行时 API",
            airKoBehavior = "不执行。声明式工具请用 MCP；提示词/技能类能力用上面的导入路径",
            level = Level.UNSUPPORTED,
        ),
        CompatRow(
            id = "prompt-json",
            title = "prompt pack JSON（Air-Ko 扩展）",
            dshFormat = "非 DSH 原生：{name, description, prompt|instructions|systemPrompt}",
            airKoBehavior = "转为 Air-Ko 提示词插件并启用；仅用于历史 Air-Ko 导入",
            level = Level.CONVERTED,
        ),
    )
}
