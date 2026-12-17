package me.rerere.rikkahub.ui.components.ai.mentionui

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.toTextFieldBuffer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 提及 / 调用胶囊展示层的纯逻辑测试：token 解析、选中记录、移除范围、颜色预设与 hex 校验。
 * 不依赖 Android / Compose 运行时；Enter 语义仍由 ChatInputEnterPolicyTest 覆盖。
 */
class MentionTokensTest {
    private fun MentionToken.sliceOf(text: String) = text.substring(start, end)

    @Test
    fun `slash and at tokens are detected with exact ranges`() {
        val text = "请 /code-review 结合 @项目设定 检查"
        val tokens = parseMentionTokens(text)
        assertEquals(2, tokens.size)
        assertEquals(MentionKind.Slash, tokens[0].kind)
        assertEquals("/code-review", tokens[0].raw)
        assertEquals(text.indexOf("/code-review"), tokens[0].start)
        assertEquals(text.indexOf("/code-review") + "/code-review".length, tokens[0].end)
        assertEquals(MentionKind.Mention, tokens[1].kind)
        assertEquals("@项目设定", tokens[1].raw)
        assertEquals(text.indexOf("@项目设定"), tokens[1].start)
        tokens.forEach { assertEquals(it.raw, it.sliceOf(text)) }
    }

    @Test
    fun `bare triggers and separators are not calls`() {
        assertTrue(parseMentionTokens("").isEmpty())
        assertTrue(parseMentionTokens("/").isEmpty())
        assertTrue(parseMentionTokens("@").isEmpty())
        assertTrue(parseMentionTokens("hello / world").isEmpty())
        assertTrue(parseMentionTokens("hello @ world").isEmpty())
        assertTrue(parseMentionTokens("hello /").isEmpty())
        assertTrue(parseMentionTokens("@ ").isEmpty())
    }

    @Test
    fun `urls words and non workspace paths are not slash calls`() {
        assertTrue(parseMentionTokens("https://example.com/a/b").isEmpty())
        assertTrue(parseMentionTokens("see http://localhost:8080/x").isEmpty())
        assertTrue(parseMentionTokens("and/or").isEmpty())
        assertTrue(parseMentionTokens("/usr/bin/env").isEmpty())
        assertTrue(parseMentionTokens("path=/tmp/file.txt").isEmpty())
    }

    @Test
    fun `workspace paths are workspace mentions with at display`() {
        val text = "看 /workspace/src/Main.kt 里的实现"
        val tokens = parseMentionTokens(text)
        assertEquals(1, tokens.size)
        val token = tokens.single()
        assertEquals(MentionKind.Workspace, token.kind)
        assertEquals("/workspace/src/Main.kt", token.raw)
        assertEquals("@/workspace/src/Main.kt", token.display)
        assertEquals(text.indexOf("/workspace"), token.start)
        assertEquals(text.indexOf("/workspace") + "/workspace/src/Main.kt".length, token.end)
    }

    @Test
    fun `bare workspace root is a workspace mention`() {
        val token = parseMentionTokens("/workspace 根目录").single()
        assertEquals(MentionKind.Workspace, token.kind)
        assertEquals("/workspace", token.raw)
        assertEquals("@/workspace", token.display)
    }

    @Test
    fun `trailing punctuation and brackets are trimmed from tokens`() {
        val text = "请用 /skill，再看 @lore。"
        val tokens = parseMentionTokens(text)
        assertEquals(listOf("/skill", "@lore"), tokens.map { it.raw })
        assertEquals(listOf(MentionKind.Slash, MentionKind.Mention), tokens.map { it.kind })

        assertEquals("/skill", parseMentionTokens("run /skill.").single().raw)
        assertEquals("/skill", parseMentionTokens("(/skill)").single().raw)
        assertEquals("@lore", parseMentionTokens("\"@lore\"").single().raw)
        assertEquals("/skill", parseMentionTokens("/skill!").single().raw)
    }

    @Test
    fun `tokens separated by punctuation without spaces are both recognized`() {
        val text = "/workspace/a.txt,/skill"
        val tokens = parseMentionTokens(text)
        assertEquals(listOf("/workspace/a.txt", "/skill"), tokens.map { it.raw })
        assertEquals(listOf(MentionKind.Workspace, MentionKind.Slash), tokens.map { it.kind })
    }

    @Test
    fun `pinned mention matches multi word name completely`() {
        val text = "@My Lore 请回答"
        // 没有选中记录时，启发式只能识别到第一个空格前
        assertEquals("@My", parseMentionTokens(text).single().raw)

        val pinned = listOf(PinnedMention(MentionKind.Mention, "@My Lore"))
        val token = parseMentionTokens(text, pinned).single()
        assertEquals(MentionKind.Mention, token.kind)
        assertEquals("@My Lore", token.raw)
        assertEquals(0, token.start)
        assertEquals("@My Lore".length, token.end)
    }

    @Test
    fun `pinned workspace path containing spaces is matched completely`() {
        val raw = "/workspace/My Docs/read me.md"
        val text = "看 $raw 吧"
        val pinned = listOf(PinnedMention(MentionKind.Workspace, raw))
        val token = parseMentionTokens(text, pinned).single()
        assertEquals(MentionKind.Workspace, token.kind)
        assertEquals(raw, token.raw)
        assertEquals("@$raw", token.display)
        assertEquals(text.indexOf(raw), token.start)
        assertEquals(text.indexOf(raw) + raw.length, token.end)
    }

    @Test
    fun `pinned multi word name is not matched inside a larger token`() {
        val pinned = listOf(PinnedMention(MentionKind.Mention, "@My Lore"))
        // 紧贴普通文字（非空白 / 标点）不算独立 token，避免把 "@My Lorex" 误认成 "@My Lore"
        val tokens = parseMentionTokens("@My Lorex", pinned)
        assertEquals(listOf("@My"), tokens.map { it.raw })
        // 文本里没有该 token 时选中记录不生效
        assertTrue(parseMentionTokens("hello world", pinned).isEmpty())
    }

    @Test
    fun `duplicate pinned mentions map one to one`() {
        val pinned = listOf(
            PinnedMention(MentionKind.Mention, "@My Lore"),
            PinnedMention(MentionKind.Mention, "@My Lore"),
        )
        val text = "@My Lore 和 @My Lore"
        val tokens = parseMentionTokens(text, pinned)
        assertEquals(2, tokens.size)
        assertEquals(listOf(0, text.lastIndexOf("@My Lore")), tokens.map { it.start })
        assertEquals(listOf("@My Lore", "@My Lore"), tokens.map { it.raw })
    }

    @Test
    fun `tokens never overlap and stay sorted by start`() {
        val text = "/skill @lore /workspace/a.txt"
        val tokens = parseMentionTokens(text)
        assertEquals(tokens.sortedBy { it.start }, tokens)
        tokens.zipWithNext().forEach { (a, b) -> assertTrue("overlap: $a $b", a.end <= b.start) }
        assertEquals(listOf("/skill", "@lore", "/workspace/a.txt"), tokens.map { it.raw })
    }

    @Test
    fun `inserted kind is inferred from insertText`() {
        assertEquals(MentionKind.Slash, mentionKindForInserted("/code-review "))
        assertEquals(MentionKind.Slash, mentionKindForInserted("/My Skill "))
        assertEquals(MentionKind.Mention, mentionKindForInserted("@My Lore "))
        assertEquals(MentionKind.Mention, mentionKindForInserted("@项目设定"))
        assertEquals(MentionKind.Workspace, mentionKindForInserted("/workspace/a.txt "))
        assertEquals(MentionKind.Workspace, mentionKindForInserted("/workspace/dir/ "))
        assertNull(mentionKindForInserted("plain text"))
        assertNull(mentionKindForInserted("/usr/bin "))
        assertNull(mentionKindForInserted("/"))
        assertNull(mentionKindForInserted("@"))
        assertNull(mentionKindForInserted(""))
    }

    @Test
    fun `removal range deletes token and one trailing space`() {
        val text = "hello /skill world"
        val token = parseMentionTokens(text).single()
        val range = mentionRemovalRange(text, token)!!
        assertEquals("hello world", text.removeRange(range.first, range.last + 1))

        val atEnd = "hello /skill"
        val endToken = parseMentionTokens(atEnd).single()
        val endRange = mentionRemovalRange(atEnd, endToken)!!
        assertEquals("hello ", atEnd.removeRange(endRange.first, endRange.last + 1))
    }

    @Test
    fun `removal keeps a single space when token has no trailing space`() {
        val text = "/skill /other"
        val first = parseMentionTokens(text).first()
        val range = mentionRemovalRange(text, first)!!
        assertEquals("/other", text.removeRange(range.first, range.last + 1))
    }

    @Test
    fun `removal range is null for stale token`() {
        val token = parseMentionTokens("hello /skill world").single()
        assertNull(mentionRemovalRange("hello /other world", token))
        assertNull(mentionRemovalRange("hello /ski", token))
        assertNull(mentionRemovalRange("", token))
    }
}

class MentionUiPaletteTest {
    @Test
    fun `hex normalization accepts six digits with or without hash`() {
        assertEquals("#0E7490", normalizeMentionHexColor("#0e7490"))
        assertEquals("#0E7490", normalizeMentionHexColor("0e7490"))
        assertEquals("#FFFFFF", normalizeMentionHexColor(" #FfFfFf "))
        assertNull(normalizeMentionHexColor(null))
        assertNull(normalizeMentionHexColor(""))
        assertNull(normalizeMentionHexColor("#FFF"))
        assertNull(normalizeMentionHexColor("#1234567"))
        assertNull(normalizeMentionHexColor("#GGGGGG"))
        assertNull(normalizeMentionHexColor("##123456"))
    }

    @Test
    fun `hex parsing and formatting round trip`() {
        assertEquals(Color(0xFF0E7490), parseMentionHexColor("#0e7490"))
        assertEquals("#0E7490", Color(0xFF0E7490).toMentionHex())
        assertEquals("#000000", Color(0xFF000000).toMentionHex())
        assertEquals("#FFFFFF", Color(0xFFFFFFFF).toMentionHex())
        assertNull(parseMentionHexColor("nope"))
    }

    @Test
    fun `dsh preset uses blue and cyan in light and dark themes`() {
        val light = MentionUiPalette.resolve(MentionUiState(preset = MentionUiPreset.DSH), dark = false)
        assertEquals(Color(0xFF0E7490), light.slash)
        assertEquals(Color(0xFF3B5BDB), light.at)
        assertEquals(Color(0xFF2563EB), light.capsuleAccent)
        assertTrue(light.tintedCapsule)

        val dark = MentionUiPalette.resolve(MentionUiState(preset = MentionUiPreset.DSH), dark = true)
        assertEquals(Color(0xFF67E8F9), dark.slash)
        assertEquals(Color(0xFF8AB4FF), dark.at)
        assertNotEquals(light.slash, dark.slash)
    }

    @Test
    fun `codex preset uses amber and emerald with neutral capsule`() {
        val light = MentionUiPalette.resolve(MentionUiState(preset = MentionUiPreset.CODEX), dark = false)
        assertEquals(Color(0xFFB45309), light.slash)
        assertEquals(Color(0xFF047857), light.at)
        assertEquals(Color(0xFF64748B), light.capsuleAccent)
        assertFalse(light.tintedCapsule)

        val dark = MentionUiPalette.resolve(MentionUiState(preset = MentionUiPreset.CODEX), dark = true)
        assertEquals(Color(0xFFFBBF24), dark.slash)
        assertEquals(Color(0xFF34D399), dark.at)
        assertFalse(dark.tintedCapsule)
    }

    @Test
    fun `dsh and codex presets are different for both token kinds`() {
        for (dark in listOf(false, true)) {
            val dsh = MentionUiPalette.resolve(MentionUiState(preset = MentionUiPreset.DSH), dark)
            val codex = MentionUiPalette.resolve(MentionUiState(preset = MentionUiPreset.CODEX), dark)
            assertNotEquals(dsh.slash, codex.slash)
            assertNotEquals(dsh.at, codex.at)
            assertNotEquals(dsh.slash, dsh.at)
            assertNotEquals(codex.slash, codex.at)
        }
    }

    @Test
    fun `custom preset uses user colors as is`() {
        val state = MentionUiState(
            preset = MentionUiPreset.CUSTOM,
            customSlashHex = "#ff0000",
            customAtHex = "00ff00",
        )
        val colors = MentionUiPalette.resolve(state, dark = true)
        assertEquals(Color(0xFFFF0000), colors.slash)
        assertEquals(Color(0xFF00FF00), colors.at)
        assertTrue(colors.tintedCapsule)
        // 自定义颜色不随主题变化
        assertEquals(colors, MentionUiPalette.resolve(state, dark = false))
    }

    @Test
    fun `custom preset falls back to dsh colors for invalid stored hex`() {
        val state = MentionUiState(
            preset = MentionUiPreset.CUSTOM,
            customSlashHex = "not-a-color",
            customAtHex = "#123456",
        )
        val light = MentionUiPalette.resolve(state, dark = false)
        assertEquals(Color(0xFF0E7490), light.slash)
        assertEquals(Color(0xFF123456), light.at)

        val dark = MentionUiPalette.resolve(state, dark = true)
        assertEquals(Color(0xFF67E8F9), dark.slash)
    }
}

/**
 * 输入框内 token 变色：直接用真实的 TextFieldState / TextFieldBuffer 验证 OutputTransformation 所走的
 * `addStyle` 路径，确认只加颜色 span，不改文本 / selection。
 */
class MentionOutputTransformationTest {
    private val visuals = MentionVisuals(
        enabled = true,
        preset = MentionUiPreset.DSH,
        dark = false,
        slash = Color(0xFF0E7490),
        at = Color(0xFF3B5BDB),
        capsuleBorder = Color.Transparent,
        capsuleContainer = Color.Transparent,
        capsuleTinted = true,
    )

    @Test
    fun `colors slash and at tokens in output buffer without changing state`() {
        val text = "请 /code-review 结合 @项目设定 检查"
        val state = TextFieldState(text)
        val buffer = state.toTextFieldBuffer()
        applyMentionTextStyles(buffer, visuals, emptyList())

        assertEquals(text, buffer.toString())
        assertEquals(text, state.text.toString())
        assertEquals(TextRange(text.length), state.selection)

        val spans = buffer.getSpanStyles(TextRange(0, buffer.length))
        assertEquals(2, spans.size)
        with(buffer) {
            val slash = spans[0]
            assertEquals("/code-review", buffer.toString().substring(slash.textRange.min, slash.textRange.max))
            assertEquals(Color(0xFF0E7490), slash.spanStyle.color)

            val at = spans[1]
            assertEquals("@项目设定", buffer.toString().substring(at.textRange.min, at.textRange.max))
            assertEquals(Color(0xFF3B5BDB), at.spanStyle.color)
        }
    }

    @Test
    fun `disabled visuals add no spans`() {
        val state = TextFieldState("请 /review @lore")
        val buffer = state.toTextFieldBuffer()
        applyMentionTextStyles(buffer, visuals.copy(enabled = false), emptyList())
        assertTrue(buffer.getSpanStyles(TextRange(0, buffer.length)).isEmpty())
    }

    @Test
    fun `workspace path gets at color`() {
        val text = "看 /workspace/src/Main.kt 的实现"
        val state = TextFieldState(text)
        val buffer = state.toTextFieldBuffer()
        applyMentionTextStyles(buffer, visuals, emptyList())
        val spans = buffer.getSpanStyles(TextRange(0, buffer.length))
        assertEquals(1, spans.size)
        with(buffer) {
            assertEquals("/workspace/src/Main.kt", buffer.toString().substring(spans.single().textRange.min, spans.single().textRange.max))
            assertEquals(Color(0xFF3B5BDB), spans.single().spanStyle.color)
        }
    }

    @Test
    fun `pinned multi word mention gets exactly one span`() {
        val text = "@My Lore hello"
        val state = TextFieldState(text)
        val buffer = state.toTextFieldBuffer()
        applyMentionTextStyles(buffer, visuals, listOf(PinnedMention(MentionKind.Mention, "@My Lore")))
        val spans = buffer.getSpanStyles(TextRange(0, buffer.length))
        assertEquals(1, spans.size)
        with(buffer) {
            assertEquals(TextRange(0, "@My Lore".length), spans.single().textRange)
            assertEquals(Color(0xFF3B5BDB), spans.single().spanStyle.color)
        }
    }
}
