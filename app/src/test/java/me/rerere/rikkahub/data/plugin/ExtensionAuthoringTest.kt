package me.rerere.rikkahub.data.plugin

import kotlinx.serialization.encodeToString
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 聊天内 AI 创作工具的纯逻辑：输入校验、落盘内容构造、安全边界。 */
class ExtensionAuthoringTest {
    @Test
    fun `skill name requires kebab case`() {
        assertEquals("weekly-review", ExtensionAuthoring.validateSkillName(" weekly-review ").getOrThrow())
        assertTrue(ExtensionAuthoring.validateSkillName("Weekly Review").isFailure)
        assertTrue(ExtensionAuthoring.validateSkillName("weekly_review").isFailure)
        assertTrue(ExtensionAuthoring.validateSkillName("").isFailure)
        assertTrue(ExtensionAuthoring.validateSkillName("a".repeat(49)).isFailure)
    }

    @Test
    fun `skill markdown roundtrips through real frontmatter parser`() {
        val md = ExtensionAuthoring.buildSkillMarkdown(
            name = "weekly-review",
            description = "Review the week",
            instructions = "# Weekly Review\n\nAsk for wins and blockers.",
            whenToUse = "When asked for a weekly review",
        ).getOrThrow()

        val frontmatter = SkillFrontmatterParser.parse(md)
        assertEquals("weekly-review", frontmatter["name"])
        assertEquals("Review the week", frontmatter["description"])
        assertEquals("When asked for a weekly review", frontmatter["whenToUse"])
        assertTrue(SkillFrontmatterParser.extractBody(md).contains("Ask for wins and blockers."))
        // 与 DSH SKILL.md 解析器互通
        val pack = DshCompat.parseSkillMarkdown(md, "SKILL.md").getOrThrow()
        assertEquals("weekly-review", pack.name)
        assertEquals("Review the week", pack.description)
    }

    @Test
    fun `skill markdown rejects missing fields and oversized body`() {
        assertTrue(ExtensionAuthoring.buildSkillMarkdown("", "d", "body").isFailure)
        assertTrue(ExtensionAuthoring.buildSkillMarkdown("ok-name", "", "body").isFailure)
        assertTrue(ExtensionAuthoring.buildSkillMarkdown("ok-name", "d", "  ").isFailure)
        assertTrue(ExtensionAuthoring.buildSkillMarkdown("ok-name", "d", "x".repeat(ExtensionAuthoring.MAX_SKILL_BODY + 1)).isFailure)
    }

    @Test
    fun `plugin manifest is deterministic per name and marked ai authored`() {
        val manifest = ExtensionAuthoring.buildPluginManifest(
            name = "Always Concise",
            description = "Answer briefly",
            prompt = "Keep every answer under 5 bullets.",
            importedAt = 100L,
        ).getOrThrow()

        assertEquals("Always Concise", manifest.name)
        assertEquals("1.0.0", manifest.version)
        assertEquals("Air-Ko AI", manifest.author)
        assertEquals("ai-prompt", manifest.kind)
        assertEquals("chat:create_plugin", manifest.source)
        assertEquals(listOf("ai-authored"), manifest.tags)
        assertEquals(100L, manifest.importedAt)
        assertTrue(manifest.id.matches(Regex("^[A-Za-z0-9_-]{1,64}$")))
        assertEquals(manifest.id, ExtensionAuthoring.buildPluginId("Always Concise"))
        assertEquals(manifest.id, ExtensionAuthoring.buildPluginId(" always concise "))
        assertFalse(manifest.id == ExtensionAuthoring.buildPluginId("Other"))
        assertTrue(parsePluginManifest(kotlinx.serialization.json.Json { encodeDefaults = true }.encodeToString(PluginManifest.serializer(), manifest)).id == manifest.id)
    }

    @Test
    fun `plugin manifest validation rejects empty prompt and bad explicit id falls back`() {
        assertTrue(ExtensionAuthoring.buildPluginManifest("Name", "d", " ").isFailure)
        assertTrue(ExtensionAuthoring.buildPluginManifest("", "d", "p").isFailure)
        val manifest = ExtensionAuthoring.buildPluginManifest("Name", "d", "p", id = "../../evil").getOrThrow()
        assertTrue(manifest.id.matches(Regex("^[A-Za-z0-9_-]{1,64}$")))
        assertFalse(manifest.id.contains(".."))
        val explicit = ExtensionAuthoring.buildPluginManifest("Name", "d", "p", id = "my-plugin_1").getOrThrow()
        assertEquals("my-plugin_1", explicit.id)
    }

    @Test
    fun `mcp accepts http and sse endpoints and sanitizes name`() {
        val http = ExtensionAuthoring.buildMcpServer(
            name = "My MCP! server",
            url = "https://mcp.example.com/mcp",
            transport = "streamable_http",
            headers = listOf("Authorization" to "Bearer abc", " " to "ignored"),
        ).getOrThrow()
        assertTrue(http is McpServerConfig.StreamableHTTPServer)
        assertEquals("https://mcp.example.com/mcp", (http as McpServerConfig.StreamableHTTPServer).url)
        assertEquals("MyMCPserver", http.commonOptions.name)
        assertEquals(listOf("Authorization" to "Bearer abc"), http.commonOptions.headers)
        assertTrue(http.commonOptions.enable)

        val sse = ExtensionAuthoring.buildMcpServer("sse-demo", "http://localhost:8080/sse", transport = "sse").getOrThrow()
        assertTrue(sse is McpServerConfig.SseTransportServer)
    }

    @Test
    fun `mcp rejects stdio invalid url and unsupported transport`() {
        val stdio = ExtensionAuthoring.buildMcpServer("local", "https://x.example/mcp", transport = "stdio")
        assertTrue(stdio.isFailure)
        assertTrue(stdio.exceptionOrNull()?.message.orEmpty().contains("stdio"))

        assertTrue(ExtensionAuthoring.buildMcpServer("x", "not a url").isFailure)
        assertTrue(ExtensionAuthoring.buildMcpServer("x", "ftp://example.com/mcp").isFailure)
        assertTrue(ExtensionAuthoring.buildMcpServer("x", "https://x.example/mcp", transport = "websocket").isFailure)

        val withBadHeader = ExtensionAuthoring.buildMcpServer(
            "x",
            "https://x.example/mcp",
            headers = listOf("X-Bad" to "line1\nline2"),
        )
        assertTrue(withBadHeader.isFailure)
    }
}
