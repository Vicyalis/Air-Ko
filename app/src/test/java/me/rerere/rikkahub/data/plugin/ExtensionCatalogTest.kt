package me.rerere.rikkahub.data.plugin

import kotlinx.serialization.encodeToString
import java.io.File
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.McpTool
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.skills.SkillMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionCatalogTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun skillDir(name: String, content: String): File {
        val dir = tempFolder.newFolder(name)
        dir.resolve("SKILL.md").writeText(content)
        return dir
    }

    private val skillMd = "---\nname: weekly-review\ndescription: Review the week\n---\n# Weekly Review\nAsk for wins and blockers."

    @Test
    fun `catalog contains plugin skill and mcp with unified enabled flags`() {
        val assistantA = Uuid.parse("00000000-0000-0000-0000-000000000001")
        val assistantB = Uuid.parse("00000000-0000-0000-0000-000000000002")
        val serverId = Uuid.parse("00000000-0000-0000-0000-000000000003")
        val mcp = McpServerConfig.StreamableHTTPServer(
            id = serverId,
            commonOptions = McpCommonOptions(
                enable = true,
                name = "demo",
                tools = listOf(McpTool(name = "search", enable = true), McpTool(name = "off", enable = false)),
            ),
            url = "https://mcp.example.com/mcp",
        )
        val settings = Settings(
            assistants = listOf(
                Assistant(id = assistantA, name = "A", enabledSkills = setOf("weekly-review")),
                Assistant(id = assistantB, name = "B", enabledSkills = setOf("weekly-review")),
            ),
            mcpServers = listOf(mcp),
        )
        val plugins = listOf(
            InstalledPlugin(
                manifest = PluginManifest(
                    id = "dsh-demo-1234",
                    name = "Prompt Pack",
                    version = "1.2.0",
                    description = "Useful prompts",
                    author = "Demo",
                    homepage = "https://github.com/demo/pack",
                    prompt = "INSTRUCTIONS body",
                    kind = "dsh-bundle",
                    source = "demo.zip",
                    skills = listOf("weekly-review"),
                    mcpServers = listOf("demo"),
                    commands = listOf("summarize"),
                    tags = listOf("dsh"),
                ),
                enabled = true,
            )
        )
        val skills = listOf(
            SkillMetadata(
                name = "weekly-review",
                description = "Review the week",
                skillDir = skillDir("weekly-review", skillMd),
            )
        )

        val catalog = buildExtensionCatalog(
            plugins = plugins,
            skills = skills,
            settings = settings,
            rawPlugin = { """{"id":"dsh-demo-1234"}""" },
            rawSkill = { skillMd },
            skillFiles = { listOf("SKILL.md") },
        )

        assertEquals(listOf(ExtensionKind.PLUGIN, ExtensionKind.SKILL, ExtensionKind.MCP), catalog.map { it.kind })

        val plugin = catalog[0]
        assertEquals("plugin:dsh-demo-1234", plugin.key)
        assertEquals("Prompt Pack", plugin.name)
        assertEquals("1.2.0", plugin.version)
        assertTrue(plugin.enabled)
        assertEquals("demo.zip", plugin.origin)
        assertEquals("INSTRUCTIONS body", plugin.prompt)
        assertTrue(plugin.raw.contains("dsh-demo-1234"))
        assertEquals(listOf("weekly-review"), plugin.bundledSkills)
        assertEquals(listOf("demo"), plugin.bundledMcpServers)
        assertEquals(listOf("summarize"), plugin.bundledCommands)
        assertTrue(plugin.capabilities.any { it.contains("系统提示词") })
        assertTrue(plugin.capabilities.any { it.contains("技能") })
        assertTrue(plugin.capabilities.any { it.contains("MCP") })

        val skill = catalog[1]
        assertEquals("skill:weekly-review", skill.key)
        assertTrue(skill.enabled)
        assertEquals("本地技能", skill.origin)
        assertTrue(skill.body.contains("Ask for wins and blockers"))
        assertTrue(skill.raw.startsWith("---"))

        val mcpItem = catalog[2]
        assertEquals("mcp:$serverId", mcpItem.key)
        assertEquals("demo", mcpItem.name)
        assertEquals("https://mcp.example.com/mcp", mcpItem.endpoint)
        assertTrue(mcpItem.enabled)
        assertEquals("Streamable HTTP · https://mcp.example.com/mcp · 工具 1 个", mcpItem.summary)
        assertTrue(mcpItem.capabilities.any { it.contains("1 个") })
        assertTrue(mcpItem.raw.contains("https://mcp.example.com/mcp"))
    }

    @Test
    fun `skill is enabled when any assistant enables it`() {
        val settings = Settings(
            assistants = listOf(
                Assistant(name = "A"),
                Assistant(name = "B", enabledSkills = setOf("weekly-review")),
            ),
        )
        val catalog = buildExtensionCatalog(
            plugins = emptyList(),
            skills = listOf(
                SkillMetadata(
                    name = "weekly-review",
                    description = "Review",
                    skillDir = skillDir("weekly-review", skillMd),
                )
            ),
            settings = settings,
        )
        assertEquals(setOf("weekly-review"), settings.enabledSkillNamesUnion())
        assertTrue(catalog.single().enabled)
    }

    @Test
    fun `disabled plugin and mcp are listed with enabled false`() {
        val serverId = Uuid.parse("00000000-0000-0000-0000-000000000003")
        val settings = Settings(
            assistants = listOf(Assistant(name = "A")),
            mcpServers = listOf(
                McpServerConfig.SseTransportServer(
                    id = serverId,
                    commonOptions = McpCommonOptions(enable = false, name = "sse"),
                    url = "https://sse.example.com/sse",
                )
            ),
        )
        val catalog = buildExtensionCatalog(
            plugins = listOf(
                InstalledPlugin(
                    manifest = PluginManifest(id = "p1", name = "P", prompt = "x"),
                    enabled = false,
                )
            ),
            skills = emptyList(),
            settings = settings,
        )
        assertEquals(2, catalog.size)
        assertFalse(catalog.first { it.kind == ExtensionKind.PLUGIN }.enabled)
        val mcp = catalog.first { it.kind == ExtensionKind.MCP }
        assertFalse(mcp.enabled)
        assertTrue(mcp.summary.startsWith("SSE"))
    }

    @Test
    fun `skill bridge manifest is valid prompt plugin carrying skill body`() {
        val manifest = buildSkillBridgeManifest(
            skillName = "weekly-review",
            description = "Review the week",
            rawSkillMd = skillMd,
            importedAt = 1234L,
        )
        assertTrue(manifest.id.matches(Regex("^[A-Za-z0-9_-]{1,64}$")))
        assertTrue(manifest.id.startsWith("skill-weekly-review-"))
        assertEquals("weekly-review", manifest.name)
        assertEquals("skill-bridge", manifest.kind)
        assertEquals("skill:weekly-review", manifest.source)
        assertEquals(listOf("weekly-review"), manifest.skills)
        assertTrue(manifest.prompt.contains("## Skill: weekly-review"))
        assertTrue(manifest.prompt.contains("Ask for wins and blockers"))
        assertFalse(manifest.prompt.contains("description: Review the week"))
        assertEquals(1234L, manifest.importedAt)
        assertEquals(manifest, buildSkillBridgeManifest("weekly-review", "Review the week", skillMd, 1234L))

        // 生成的 manifest 能被真正的插件解析器接受（同一校验路径）
        val reparsed = parsePluginManifest(kotlinx.serialization.json.Json { encodeDefaults = true }.encodeToString(PluginManifest.serializer(), manifest))
        assertNotNull(reparsed)
        assertEquals(manifest.id, reparsed.id)
        assertEquals(manifest.prompt, reparsed.prompt)
    }
}
