package me.rerere.rikkahub.ui.components.ai

import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * W1 7/8：Enter 语义真值表（候选/无候选、sendOnEnter、裸触发、Shift、composing、发送中、越界索引）。
 */
class ChatInputEnterPolicyTest {
    private fun decide(
        text: String = "hello",
        selection: TextRange = TextRange(text.length),
        compositionActive: Boolean = false,
        completionSize: Int = 0,
        selectedIndex: Int = 0,
        sendOnEnter: Boolean = true,
        isEmpty: Boolean = text.isBlank(),
        isSending: Boolean = false,
        shiftPressed: Boolean = false,
    ) = decideChatInputEnter(
        text = text,
        selection = selection,
        compositionActive = compositionActive,
        completionSize = completionSize,
        selectedIndex = selectedIndex,
        sendOnEnter = sendOnEnter,
        isEmpty = isEmpty,
        isSending = isSending,
        shiftPressed = shiftPressed,
    )

    @Test
    fun `enter sends when sendOnEnter is on and no completion is visible`() {
        assertEquals(ChatInputEnterAction.Send, decide(text = "hello"))
    }

    @Test
    fun `enter inserts newline when sendOnEnter is off and no completion is visible`() {
        assertEquals(ChatInputEnterAction.Newline, decide(text = "hello", sendOnEnter = false))
        assertEquals(ChatInputEnterAction.Newline, decide(text = "", sendOnEnter = false))
    }

    @Test
    fun `blank input is never sent`() {
        assertEquals(ChatInputEnterAction.Newline, decide(text = "", sendOnEnter = true))
        assertEquals(ChatInputEnterAction.Newline, decide(text = "   \n ", sendOnEnter = true))
    }

    @Test
    fun `attachment only input still sends with blank text`() {
        // 只有图片/文件、文本为空：isEmpty=false 时应发送
        assertEquals(
            ChatInputEnterAction.Send,
            decide(text = "", isEmpty = false, sendOnEnter = true),
        )
    }

    @Test
    fun `completion visible selects and sends when sendOnEnter is on`() {
        assertEquals(
            ChatInputEnterAction.SelectAndSend(0),
            decide(text = "/sk", completionSize = 3, selectedIndex = 0, sendOnEnter = true),
        )
        assertEquals(
            ChatInputEnterAction.SelectAndSend(2),
            decide(text = "/sk", completionSize = 3, selectedIndex = 2, sendOnEnter = true),
        )
    }

    @Test
    fun `completion visible only fills when sendOnEnter is off`() {
        assertEquals(
            ChatInputEnterAction.SelectOnly(1),
            decide(text = "/sk", completionSize = 3, selectedIndex = 1, sendOnEnter = false),
        )
    }

    @Test
    fun `bare slash and at triggers select a candidate instead of sending the bare character`() {
        for (text in listOf("/", "@", " / ", "\n@\n")) {
            assertEquals(
                "text=$text must select instead of sending",
                ChatInputEnterAction.SelectAndSend(0),
                decide(text = text, completionSize = 2, selectedIndex = 0, sendOnEnter = true),
            )
            assertEquals(
                "text=$text must select only when sendOnEnter is off",
                ChatInputEnterAction.SelectOnly(0),
                decide(text = text, completionSize = 2, selectedIndex = 0, sendOnEnter = false),
            )
        }
    }

    @Test
    fun `bare trigger without any candidate falls back to normal send rule`() {
        // 没有任何候选时按普通文本处理（sendOnEnter 开 → 发送；关 → 换行）
        assertEquals(ChatInputEnterAction.Send, decide(text = "/", completionSize = 0, sendOnEnter = true))
        assertEquals(ChatInputEnterAction.Newline, decide(text = "/", completionSize = 0, sendOnEnter = false))
    }

    @Test
    fun `shift enter always inserts newline even with completion`() {
        assertEquals(
            ChatInputEnterAction.Newline,
            decide(text = "/sk", completionSize = 3, selectedIndex = 1, shiftPressed = true),
        )
        assertEquals(
            ChatInputEnterAction.Newline,
            decide(text = "hello", shiftPressed = true),
        )
    }

    @Test
    fun `ime composing enter never sends or selects`() {
        assertEquals(
            ChatInputEnterAction.None,
            decide(text = "nihao", compositionActive = true, sendOnEnter = true),
        )
        assertEquals(
            ChatInputEnterAction.None,
            decide(text = "/sk", completionSize = 3, compositionActive = true, sendOnEnter = true),
        )
        assertEquals(
            ChatInputEnterAction.None,
            decide(text = "nihao", compositionActive = true, sendOnEnter = false),
        )
        assertEquals(
            ChatInputEnterAction.None,
            decide(text = "/sk", completionSize = 3, compositionActive = true, shiftPressed = true),
        )
    }

    @Test
    fun `enter is ignored while select and send is already in flight`() {
        assertEquals(
            ChatInputEnterAction.None,
            decide(text = "hello", isSending = true, sendOnEnter = true),
        )
        assertEquals(
            ChatInputEnterAction.None,
            decide(text = "/sk", completionSize = 3, isSending = true, sendOnEnter = true),
        )
        // 发送中也不能把候选选中两次
        assertEquals(
            ChatInputEnterAction.None,
            decide(text = "/sk", completionSize = 3, isSending = true, sendOnEnter = false),
        )
    }

    @Test
    fun `out of range selected index falls back to a valid candidate`() {
        // 列表刷新后高亮索引可能越界
        assertEquals(
            ChatInputEnterAction.SelectAndSend(2),
            decide(text = "/sk", completionSize = 3, selectedIndex = 99, sendOnEnter = true),
        )
        assertEquals(
            ChatInputEnterAction.SelectAndSend(0),
            decide(text = "/sk", completionSize = 3, selectedIndex = -1, sendOnEnter = true),
        )
        // 列表缩短到 1 项
        assertEquals(
            ChatInputEnterAction.SelectAndSend(0),
            decide(text = "/sk", completionSize = 1, selectedIndex = 5, sendOnEnter = true),
        )
        assertEquals(
            ChatInputEnterAction.SelectOnly(0),
            decide(text = "/sk", completionSize = 1, selectedIndex = 5, sendOnEnter = false),
        )
    }

    @Test
    fun `candidate list refresh while index stale still selects the item at the clamped index`() {
        // 之前高亮第 3 项，列表刷新后只剩 2 项 → 夹到第 2 项
        val action = decide(text = "/x", completionSize = 2, selectedIndex = 3, sendOnEnter = true)
        assertEquals(ChatInputEnterAction.SelectAndSend(1), action)
    }
}
