package me.rerere.rikkahub.data.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DshCompatTest {
    @Test
    fun `skill markdown frontmatter is parsed into prompt pack`() {
        val md = """
            ---
            name: weekly-review
            description: Review the week and plan next steps
            ---

            # Weekly Review

            Ask for wins, blockers and next week's top three outcomes.
        """.trimIndent()
        val pack = DshCompat.parseSkillMarkdown(md, "SKILL.md").getOrThrow()
        assertEquals("weekly-review", pack.name)
        assertEquals("Review the week and plan next steps", pack.description)
        assertTrue(pack.prompt.contains("Weekly Review"))
        assertFalse(pack.prompt.contains("name: weekly-review"))
    }

    @Test
    fun `plain markdown without frontmatter uses filename`() {
        val pack = DshCompat.parseSkillMarkdown("# My skill\n\nDo the thing.", "my-skill.md").getOrThrow()
        assertEquals("my-skill", pack.name)
        assertTrue(pack.prompt.contains("Do the thing"))
    }

    @Test
    fun `prompt pack json supports instructions alias`() {
        val pack = DshCompat.parsePromptPackJson("""{"name":"Debugger","description":"Debug helper","instructions":"Always reproduce first."}""").getOrThrow()
        assertEquals("Debugger", pack.name)
        assertEquals("Always reproduce first.", pack.prompt)
    }

    @Test
    fun `prompt pack json supports skills list`() {
        val pack = DshCompat.parsePromptPackJson("""{"name":"Bundle","skills":[{"name":"One","prompt":"alpha"},{"name":"Two","instructions":"beta"}]}""").getOrThrow()
        assertTrue(pack.prompt.contains("alpha"))
        assertTrue(pack.prompt.contains("beta"))
    }

    @Test
    fun `plugin without prompt is rejected instead of pretending host plugins work`() {
        val result = DshCompat.parsePromptPackJson("""{"name":"Cordis Host Plugin","cordis":{"patch":"cordis.patch.yml"},"main":"index.js"}""")
        assertTrue(result.isFailure)
    }

    @Test
    fun `converted manifest is a valid prompt plugin json`() {
        val pack = DshCompat.SkillPack("Weekly Review", "desc", "Do the review", "SKILL.md")
        val json = DshCompat.toAirKoPluginJson(pack)
        val obj = Json.parseToJsonElement(json).jsonObject
        assertEquals("Weekly Review", obj["name"]?.jsonPrimitive?.content)
        assertTrue(obj["id"]!!.jsonPrimitive.content.matches(Regex("^[A-Za-z0-9_-]{1,64}$")))
        assertTrue(obj["prompt"]!!.jsonPrimitive.content.contains("Do the review"))
        assertTrue(obj["version"]!!.jsonPrimitive.content.endsWith("-dsh"))
        val parsed = parsePluginManifest(json)
        assertEquals(parsed.id, obj["id"]!!.jsonPrimitive.content)
    }

    @Test
    fun `whenToUse is parsed from real dsh frontmatter`() {
        val md = """
            ---
            name: weekly-review
            description: Review the week
            whenToUse: When the user asks for a weekly review
            ---

            Body text
        """.trimIndent()
        val pack = DshCompat.parseSkillMarkdown(md, "SKILL.md").getOrThrow()
        assertEquals("When the user asks for a weekly review", pack.whenToUse)
        assertEquals("Body text", pack.prompt)
        assertTrue(DshCompat.isDshSkillName("weekly-review"))
        assertFalse(DshCompat.isDshSkillName("Weekly Review"))
    }

    @Test
    fun `compat matrix covers runnable converted and unsupported layers`() {
        val levels = DshCompat.compatMatrix.map { it.level }.toSet()
        assertEquals(
            setOf(DshCompat.Level.SUPPORTED, DshCompat.Level.CONVERTED, DshCompat.Level.UNSUPPORTED),
            levels,
        )
        assertTrue(DshCompat.compatMatrix.any { it.id == "skill-md" && it.level == DshCompat.Level.SUPPORTED })
        assertTrue(DshCompat.compatMatrix.any { it.id == "host-js" && it.level == DshCompat.Level.UNSUPPORTED })
        assertTrue(DshCompat.compatMatrix.any { it.id == "client-ui" && it.level == DshCompat.Level.UNSUPPORTED })
        assertTrue(DshCompat.compatMatrix.any { it.id == "bundle-mcp" && it.level == DshCompat.Level.CONVERTED })
    }

    @Test
    fun `stable id is deterministic and includes source hash`() {
        val a = DshCompat.SkillPack("My Skill", "", "x", "SKILL.md")
        assertEquals(DshCompat.stableId(a), DshCompat.stableId(a.copy(prompt = "changed")))
        assertTrue(DshCompat.stableId(a).startsWith("dsh-my-skill-"))
        assertFalse(DshCompat.stableId(a) == DshCompat.stableId(a.copy(source = "OTHER.md")))
    }
}
