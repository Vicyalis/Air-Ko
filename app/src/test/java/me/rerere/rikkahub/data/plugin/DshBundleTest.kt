package me.rerere.rikkahub.data.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DSH bundle 解析 & 安装计划：对照 DSH 0.3.0-rc.2 真实格式
 * （SKILL.md frontmatter、package.json dsh.bundle.patch、cordis.patch.yml 的 dsh-mcp-client 行）。
 */
class DshBundleTest {
    private fun files(vararg entries: Pair<String, String>): Map<String, ByteArray> =
        entries.associate { (path, text) -> path to text.toByteArray(Charsets.UTF_8) }

    private val skillMd = """
        ---
        name: weekly-review
        description: Review the week and plan next steps
        whenToUse: When the user asks for a weekly review
        ---

        # Weekly Review

        Ask for wins, blockers and next week's top three outcomes.
    """.trimIndent()

    private val packageJson = """
        {
          "name": "@demo/dsh-prompt-pack",
          "version": "1.2.0",
          "description": "raw package description",
          "author": {"name": "Demo Author"},
          "license": "MIT",
          "homepage": "https://github.com/demo/pack",
          "dsh": {"bundle": {"patch": "./cordis.patch.yml"}},
          "engines": {"dsh": ">=0.2.0"}
        }
    """.trimIndent()

    private val patch = """
        - insert:
            - id: demo-mcp
              name: '@deepseek-ai/dsh-mcp-client'
              config:
                serverName: demo
                transport: streamable-http
                url: https://mcp.example.com/mcp
                headers:
                  Authorization: "Bearer token"
            - id: local-mcp
              name: '@deepseek-ai/dsh-mcp-client'
              config:
                serverName: local
                transport: stdio
                command: node
                args: ["server.js"]
                env:
                  DEBUG: "1"
    """.trimIndent()

    @Test
    fun `real dsh skill markdown parses yaml frontmatter and whenToUse`() {
        val pack = DshCompat.parseSkillMarkdown(skillMd, "skills/weekly-review/SKILL.md").getOrThrow()
        assertEquals("weekly-review", pack.name)
        assertEquals("Review the week and plan next steps", pack.description)
        assertEquals("When the user asks for a weekly review", pack.whenToUse)
        assertTrue(pack.prompt.startsWith("# Weekly Review"))
        assertFalse(pack.prompt.contains("name: weekly-review"))
        assertTrue(DshCompat.isDshSkillName(pack.name))
        assertFalse(DshCompat.isDshSkillName("Weekly Review"))
        assertEquals("weekly-review", DshCompat.normalizeSkillName("Weekly  Review!!"))
    }

    @Test
    fun `multiline frontmatter description is supported`() {
        val md = """
            ---
            name: long-desc
            description: >
              First line
              second line
            ---
            Body
        """.trimIndent()
        val pack = DshCompat.parseSkillMarkdown(md, "SKILL.md").getOrThrow()
        assertTrue(pack.description.contains("First line"))
        assertTrue(pack.description.contains("second line"))
        assertEquals("Body", pack.prompt)
    }

    @Test
    fun `bundle parse extracts skills prompt commands and http mcp`() {
        val bundle = DshBundleParser.parse(
            files(
                "package/package.json" to packageJson,
                "package/locale/en.json" to """{"meta":{"title":"Prompt Pack","description":"Useful prompts"}}""",
                "package/cordis.patch.yml" to patch,
                "package/INSTRUCTIONS.md" to "Always answer with a one-line summary first.",
                "package/skills/weekly-review/SKILL.md" to skillMd,
                "package/skills/weekly-review/reference.md" to "Reference notes",
                "package/skills/second-skill/SKILL.md" to "---\nname: second-skill\ndescription: Second\n---\nSecond body",
                "package/commands/summarize.md" to "---\nname: summarize\ndescription: Summarize text\n---\nSummarize the input in 3 bullets.",
            )
        )

        assertEquals("@demo/dsh-prompt-pack", bundle.packageName)
        assertEquals("Prompt Pack", bundle.title)
        assertEquals("Useful prompts", bundle.description)
        assertEquals("1.2.0", bundle.version)
        assertEquals("Demo Author", bundle.author)
        assertEquals("MIT", bundle.license)
        assertEquals(">=0.2.0", bundle.enginesDsh)
        assertFalse(bundle.hasHostCode)
        assertFalse(bundle.hasClientCode)
        assertEquals(2, bundle.skills.size)
        val weekly = bundle.skills.first { it.name == "weekly-review" }
        assertEquals("When the user asks for a weekly review", weekly.whenToUse)
        assertEquals(2, weekly.files.size)
        assertTrue(weekly.files.containsKey("reference.md"))
        assertEquals("Always answer with a one-line summary first.", bundle.prompt)
        assertTrue(bundle.promptFile.orEmpty().endsWith("INSTRUCTIONS.md"))
        assertEquals(1, bundle.commands.size)
        assertEquals("summarize", bundle.commands.single().name)
        assertTrue(bundle.composedPrompt.orEmpty().contains("### Command: summarize"))
        assertTrue(bundle.composedPrompt.orEmpty().contains("Always answer"))

        assertEquals(2, bundle.mcpServers.size)
        val http = bundle.mcpServers.first { it.serverName == "demo" }
        assertEquals(DshMcpTransport.STREAMABLE_HTTP, http.transport)
        assertTrue(http.supportedOnAndroid)
        assertEquals(listOf("Authorization" to "Bearer token"), http.headers)
        val stdio = bundle.mcpServers.first { it.serverName == "local" }
        assertEquals(DshMcpTransport.STDIO, stdio.transport)
        assertFalse(stdio.supportedOnAndroid)
        assertEquals(listOf("server.js"), stdio.args)
        assertEquals(listOf("DEBUG" to "1"), stdio.env)
    }

    @Test
    fun `install plan keeps installable parts and reports unsupported stdio honestly`() {
        val bundle = DshBundleParser.parse(
            files(
                "package.json" to packageJson,
                "locale/en.json" to """{"meta":{"title":"Prompt Pack"}}""",
                "cordis.patch.yml" to patch,
                "INSTRUCTIONS.md" to "Prompt body",
                "skills/weekly-review/SKILL.md" to skillMd,
            )
        )
        val plan = DshBundleParser.plan(bundle, "demo.zip")

        assertTrue(plan.canInstallAnything)
        assertNotNull(plan.prompt)
        assertEquals(1, plan.skills.size)
        assertEquals(1, plan.mcpServers.size)
        assertEquals("demo", plan.mcpServers.single().serverName)
        assertEquals(1, plan.skippedMcp.size)
        assertEquals("local", plan.skippedMcp.single().serverName)
        assertTrue(plan.warnings.any { it.contains("stdio") })
        assertTrue(plan.unsupported.any { it.contains("stdio") })
        assertTrue(plan.pluginId.matches(Regex("^[A-Za-z0-9_-]{1,64}$")))
        assertEquals(plan.pluginId, DshBundleParser.plan(bundle, "demo.zip").pluginId)
        assertFalse(plan.pluginId == DshBundleParser.plan(bundle, "other.zip").pluginId)
    }

    @Test
    fun `host js bundle is marked unsupported instead of pretending to run`() {
        val bundle = DshBundleParser.parse(
            files(
                "package.json" to """
                    {
                      "name": "@demo/host-plugin",
                      "version": "0.3.0",
                      "dsh": {"bundle": {"patch": "./cordis.patch.yml"}, "client": {"entry": "./client.js"}},
                      "main": "index.js",
                      "exports": {".": "./index.js"}
                    }
                """.trimIndent(),
                "cordis.patch.yml" to """
                    - insert:
                        - id: host-row
                          name: '@demo/host-plugin'
                          config: {}
                """.trimIndent(),
                "index.js" to "export function apply(ctx) { ctx.tools.register({}) }",
                "client.js" to "export default {}",
            )
        )

        assertTrue(bundle.hasHostCode)
        assertTrue(bundle.hasClientCode)
        assertEquals(listOf("@demo/host-plugin"), bundle.hostRows)
        assertTrue(bundle.unsupportedReasons.any { it.contains("Host") })
        assertTrue(bundle.unsupportedReasons.any { it.contains("Client") })

        val plan = DshBundleParser.plan(bundle, "host.tgz")
        assertFalse(plan.canInstallAnything)
        assertTrue(plan.unsupported.isNotEmpty())
        assertEquals(0, plan.skills.size)
        assertNull(plan.prompt)
    }

    @Test
    fun `cordis patch with dynamic js tags still yields static mcp rows`() {
        val bundle = DshBundleParser.parse(
            files(
                "package.json" to """{"name":"@demo/js-tags","version":"1.0.0","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}}""",
                "cordis.patch.yml" to """
                    - insert:
                        - id: dynamic-row
                          name: '@deepseek-ai/dsh-mcp-client'
                          disabled: !!js "!ctx.get('profileContext')"
                          config:
                            serverName: dynamic
                            transport: streamable-http
                            url: !!js https://mcp.example.com/mcp
                    - insert:
                        - id: other
                          name: '@deepseek-ai/dsh-other'
                          config:
                            root: !!js dshHomePath('sessions')
                """.trimIndent(),
            )
        )
        assertEquals(1, bundle.mcpServers.size)
        assertEquals("dynamic", bundle.mcpServers.single().serverName)
        assertEquals("https://mcp.example.com/mcp", bundle.mcpServers.single().url)
        assertTrue(bundle.hostRows.contains("@deepseek-ai/dsh-other"))
        assertTrue(bundle.warnings.none { it.contains("解析失败") })
    }

    @Test
    fun `skill-only bundle installs skills without inventing a prompt plugin`() {
        val bundle = DshBundleParser.parse(
            files(
                "SKILL.md" to skillMd,
                "note.md" to "supporting note",
            )
        )
        assertEquals(1, bundle.skills.size)
        assertNull(bundle.prompt)
        val plan = DshBundleParser.plan(bundle, "weekly-review.zip")
        assertTrue(plan.canInstallAnything)
        assertEquals(1, plan.skills.size)
        assertNull(plan.prompt)
        assertFalse(bundle.hasHostCode)
    }

    @Test
    fun `invalid or missing package json is tolerated`() {
        val bundle = DshBundleParser.parse(
            files(
                "README.md" to "hello",
                "package.json" to "{not json",
            )
        )
        assertTrue(bundle.warnings.any { it.contains("package.json") })
        assertFalse(bundle.hasInstallableContent)
        assertEquals(0, bundle.skills.size)
    }
}
