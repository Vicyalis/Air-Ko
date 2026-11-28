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
