package me.rerere.ai.ui

import me.rerere.ai.core.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageTokenLimitTest {
    private fun msg(text: String, checkpoint: Boolean = false) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = listOf(UIMessagePart.Text(text)),
        isContextCheckpoint = checkpoint,
    )

    @Test
    fun underBudgetReturnsOriginalList() {
        val messages = listOf(msg("a"), msg("b"))
        assertEquals(messages, messages.limitContextByTokens(100_000))
    }

    @Test
    fun nonPositiveBudgetIsUnlimited() {
        val messages = listOf(msg("a"), msg("b"))
        assertEquals(messages, messages.limitContextByTokens(0))
        assertEquals(messages, messages.limitContextByTokens(-1))
    }

    @Test
    fun overBudgetDropsPrefixAndKeepsTail() {
        val messages = (1..20).map { msg("message " + it + " " + "x".repeat(400)) }
        val limited = messages.limitContextByTokens(1000)
        assertTrue(limited.isNotEmpty())
        assertTrue(limited.size < messages.size)
        assertEquals(messages.last(), limited.last())
    }

    @Test
    fun checkpointIsPreservedWhenTruncating() {
        val checkpoint = msg("summary", checkpoint = true)
        val messages = listOf(msg("old"), checkpoint) + (1..20).map { msg("m" + it + " " + "y".repeat(400)) }
        val limited = messages.limitContextByTokens(1000)
        assertEquals(checkpoint, limited.first())
        assertEquals(messages.last(), limited.last())
    }

    private fun system(text: String) = UIMessage(
        role = MessageRole.SYSTEM,
        parts = listOf(UIMessagePart.Text(text)),
    )

    private fun user(text: String) = UIMessage(
        role = MessageRole.USER,
        parts = listOf(UIMessagePart.Text(text)),
    )

    @Test
    fun `system is preserved when long history exceeds budget`() {
        val sys = system("you are a helpful assistant")
        val messages = listOf(sys) + (1..20).map { user("message $it " + "x".repeat(400)) }

        val limited = messages.trimContextPreservingSystem(1000)

        assertEquals(sys, limited.first())
        assertEquals(sys.parts, limited.first().parts)
        assertTrue(limited.size < messages.size)
        assertEquals(messages.last(), limited.last())
        // 其余历史仍按原顺序保留为后缀
        assertEquals(messages.takeLast(limited.size - 1), limited.drop(1))
    }

    @Test
    fun `all system messages survive trimming in original order and position`() {
        val sys1 = system("persona prompt")
        val sys2 = system("tool system prompt")
        val sys3 = system("workspace reminder")
        val history = (1..20).map { user("history $it " + "y".repeat(400)) }
        // 注入的 system 既可能追加在最前，也可能穿插在历史中，模拟 transformer 注入
        val messages = listOf(sys1) + history.take(5) + sys2 + history.drop(5).take(5) + sys3 + history.drop(10)

        val limited = messages.trimContextPreservingSystem(1200)

        assertEquals(listOf(sys1, sys2, sys3), limited.filter { it.role == MessageRole.SYSTEM })
        assertTrue(limited.size < messages.size)
        assertEquals(history.last(), limited.last())
        val positions = listOf(sys1, sys2, sys3).map { limited.indexOf(it) }
        assertEquals(positions.sorted(), positions)
    }

    @Test
    fun `checkpoint and system are both kept while ordinary history is trimmed`() {
        val sys = system("system prompt")
        val checkpoint = msg("summary", checkpoint = true)
        val messages = listOf(sys) + (1..10).map { user("old $it " + "z".repeat(400)) } +
            checkpoint + (1..20).map { user("new $it " + "y".repeat(400)) }

        val limited = messages.trimContextPreservingSystem(1500)

        assertEquals(sys, limited.first())
        assertTrue(limited.contains(checkpoint))
        assertEquals(messages.last(), limited.last())
        assertTrue(limited.size < messages.size)
        // 检查点之前的普通历史被裁掉
        assertTrue(limited.none { it in messages.subList(1, 11) })
    }

    @Test
    fun `huge system larger than budget is never dropped and keeps minimal history`() {
        val sys = system("s".repeat(4000))
        val history = listOf(user("q1"), msg("a1"), user("q2"), msg("a2"))
        val messages = listOf(sys) + history
        assertTrue(sys.estimateTokens() > 100)

        val limited = messages.trimContextPreservingSystem(100)

        assertEquals(sys, limited.first())
        assertEquals(listOf(sys, history.last()), limited)
    }

    @Test
    fun `huge system keeps tool call together with its user message`() {
        val sys = system("s".repeat(4000))
        val toolMessage = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(
                UIMessagePart.Tool(toolCallId = "call1", toolName = "test_tool", input = "{}", output = emptyList())
            ),
        )
        val history = listOf(user("q1"), msg("a1"), user("q2"), toolMessage)
        val limited = (listOf(sys) + history).trimContextPreservingSystem(100)

        assertEquals(listOf(sys, history[2], toolMessage), limited)
    }

    @Test
    fun `huge system still keeps checkpoint`() {
        val sys = system("s".repeat(4000))
        val checkpoint = msg("summary", checkpoint = true)
        val history = listOf(user("q1"), checkpoint, msg("a1"), user("q2"), msg("a2"))
        val limited = (listOf(sys) + history).trimContextPreservingSystem(100)

        assertEquals(sys, limited.first())
        assertTrue(limited.contains(checkpoint))
        assertEquals(history.last(), limited.last())
    }

    @Test
    fun `exact system plus history over budget does not drop system`() {
        val sys = system("system prompt")
        val messages = listOf(sys) + (1..20).map { msg("m$it " + "w".repeat(300)) }
        val budget = sys.estimateTokens() + 10 // historyBudget 很小，接近 0

        val limited = messages.trimContextPreservingSystem(budget)

        assertEquals(sys, limited.first())
        assertEquals(messages.last(), limited.last())
        assertTrue(limited.size < messages.size)
    }

    @Test
    fun `without system behaves like legacy token limit`() {
        val messages = (1..20).map { msg("message " + it + " " + "x".repeat(400)) }
        val budget = 1000
        assertEquals(messages.limitContextByTokens(budget), messages.trimContextPreservingSystem(budget))
        assertEquals(messages, messages.trimContextPreservingSystem(100_000))
        assertEquals(messages, messages.trimContextPreservingSystem(0))
        assertEquals(messages, messages.trimContextPreservingSystem(-1))
    }

    @Test
    fun estimateGrowsWithContent() {
        val short = msg("hello")
        val long = msg("hello hello hello hello hello hello")
        assertTrue(long.estimateTokens() > short.estimateTokens())
        val cjk = msg("你好世界")
        val ascii = msg("abcd")
        assertTrue(cjk.estimateTokens() >= ascii.estimateTokens())
    }
}
