package me.rerere.rikkahub.data.plugin

import java.security.MessageDigest
import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.sanitizeMcpServerName
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 聊天中由 AI 创建 Skill / 插件 / MCP 的纯校验与构造逻辑。
 * 不依赖 Android，便于单测；真正的落盘在 [me.rerere.rikkahub.data.ai.tools.local.ExtensionAuthoringTools]。
 */
object ExtensionAuthoring {
    const val MAX_SKILL_DESCRIPTION = 1024
    const val MAX_SKILL_BODY = 64 * 1024
    const val MAX_PLUGIN_PROMPT = 32 * 1024
    const val MAX_PLUGIN_DESCRIPTION = 1000

    private val SKILL_NAME = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
    private val PLUGIN_ID = Regex("^[A-Za-z0-9_-]{1,64}$")

    /** 校验并返回规范技能名。新建技能强制 DSH 同款 kebab-case。 */
    fun validateSkillName(raw: String): Result<String> {
        val name = raw.trim()
        if (name.isEmpty()) return Result.failure(IllegalArgumentException("name is required"))
        if (name.length > 48) return Result.failure(IllegalArgumentException("name must be at most 48 characters"))
        if (!SKILL_NAME.matches(name)) {
            return Result.failure(IllegalArgumentException("name must be kebab-case: lowercase letters/digits separated by '-', e.g. weekly-review"))
        }
        return Result.success(name)
    }

    /** 生成完整 SKILL.md（YAML frontmatter + 正文）。 */
    fun buildSkillMarkdown(name: String, description: String, instructions: String, whenToUse: String? = null): Result<String> {
        val validName = validateSkillName(name).getOrElse { return Result.failure(it) }
        val desc = description.trim()
        if (desc.isEmpty()) return Result.failure(IllegalArgumentException("description is required"))
        if (desc.length > MAX_SKILL_DESCRIPTION) {
            return Result.failure(IllegalArgumentException("description must be at most $MAX_SKILL_DESCRIPTION characters"))
        }
        val body = instructions.trim()
        if (body.isEmpty()) return Result.failure(IllegalArgumentException("instructions is required"))
        if (body.length > MAX_SKILL_BODY) {
            return Result.failure(IllegalArgumentException("instructions must be at most ${MAX_SKILL_BODY / 1024} KB"))
        }
        val frontmatter = buildMap<String, Any?> {
            put("name", validName)
            put("description", desc)
            whenToUse?.trim()?.takeIf { it.isNotEmpty() }?.let { put("whenToUse", it.take(MAX_SKILL_DESCRIPTION)) }
        }
        return Result.success(SkillFrontmatterParser.compose(frontmatter, body))
    }

    /** 由 AI 输入构造提示词插件清单；同名插件 id 稳定（重装即更新）。 */
    fun buildPluginManifest(
        name: String,
        description: String,
        prompt: String,
        version: String = "1.0.0",
        author: String = "Air-Ko AI",
        id: String? = null,
        importedAt: Long = System.currentTimeMillis(),
    ): Result<PluginManifest> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return Result.failure(IllegalArgumentException("name is required"))
        if (cleanName.length > 120) return Result.failure(IllegalArgumentException("name must be at most 120 characters"))
        val body = prompt.trim()
        if (body.isEmpty()) return Result.failure(IllegalArgumentException("prompt is required"))
        if (body.length > MAX_PLUGIN_PROMPT) {
            return Result.failure(IllegalArgumentException("prompt must be at most ${MAX_PLUGIN_PROMPT / 1024} KB"))
        }
        val desc = description.trim()
        if (desc.length > MAX_PLUGIN_DESCRIPTION) {
            return Result.failure(IllegalArgumentException("description must be at most $MAX_PLUGIN_DESCRIPTION characters"))
        }
        val cleanVersion = version.trim().ifEmpty { "1.0.0" }
        if (cleanVersion.length > 32) return Result.failure(IllegalArgumentException("version must be at most 32 characters"))
        val cleanAuthor = author.trim().take(120).ifEmpty { "Air-Ko AI" }
        val cleanId = id?.trim()?.takeIf { PLUGIN_ID.matches(it) }
            ?: buildPluginId(cleanName)
        return Result.success(
            PluginManifest(
                id = cleanId,
                name = cleanName,
                version = cleanVersion,
                description = desc,
                author = cleanAuthor,
                prompt = body,
                kind = "ai-prompt",
                source = "chat:create_plugin",
                tags = listOf("ai-authored"),
                importedAt = importedAt,
            )
        )
    }

    /** `ai-<slug>-<8位hash>`：同名（忽略大小写）稳定映射到同一 id，便于更新同一插件。 */
    fun buildPluginId(name: String): String {
        val slug = DshCompat.normalizeSkillName(name, "plugin").take(40)
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(name.trim().lowercase().toByteArray())
            .take(4)
            .joinToString("") { "%02x".format(it) }
        return "ai-$slug-$hash".take(64)
    }

    /** 由 AI 输入构造 MCP server 配置；只支持 Air-Ko 能直连的 http/https Streamable HTTP / SSE。 */
    fun buildMcpServer(
        name: String,
        url: String,
        transport: String = "streamable_http",
        headers: List<Pair<String, String>> = emptyList(),
        enable: Boolean = true,
    ): Result<McpServerConfig> {
        val cleanUrl = url.trim()
        val parsed = cleanUrl.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("url must be a valid http(s) URL"))
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            return Result.failure(IllegalArgumentException("url must use http or https"))
        }
        val finalHeaders = headers
            .map { it.first.trim() to it.second.trim() }
            .filter { it.first.isNotEmpty() && it.second.isNotEmpty() }
            .take(16)
        if (finalHeaders.any { it.first.contains('\n') || it.first.contains('\r') || it.second.contains('\n') || it.second.contains('\r') }) {
            return Result.failure(IllegalArgumentException("headers must not contain control characters"))
        }
        val baseName = sanitizeMcpServerName(name, fallback = "aikomcp")
        val common = McpCommonOptions(enable = enable, name = baseName, headers = finalHeaders)
        return when (transport.trim().lowercase().replace('-', '_')) {
            "", "streamable_http", "streamablehttp", "http" ->
                Result.success(McpServerConfig.StreamableHTTPServer(commonOptions = common, url = cleanUrl))

            "sse" -> Result.success(McpServerConfig.SseTransportServer(commonOptions = common, url = cleanUrl))
            "stdio" -> Result.failure(
                IllegalArgumentException("stdio MCP is not supported on Android; use a remote streamable_http or sse endpoint")
            )

            else -> Result.failure(IllegalArgumentException("transport must be 'streamable_http' or 'sse'"))
        }
    }
}
