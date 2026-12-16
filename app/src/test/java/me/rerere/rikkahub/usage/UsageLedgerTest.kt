package me.rerere.rikkahub.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageLedgerTest {
    private fun record(
        id: String,
        kind: String,
        input: Int? = null,
        output: Int? = null,
        cache: Int? = null,
        total: Int? = null,
    ) = UsageRecord(
        id = id,
        at = 1000L,
        kind = kind,
        inputTokens = input,
        outputTokens = output,
        cacheReadTokens = cache,
        totalTokens = total,
        modelId = "m1",
    )

    @Test
    fun `summarize counts every request and groups by kind`() {
        val list = listOf(
            record("1", "chat", 100, 20, 10),
            record("2", "chat", 50, 5, 0),
            record("3", "title", 30, 4),
        )
        val s = UsageLedger.summarize(list)
        assertEquals(3, s.requests)
        assertEquals(180L, s.inputTokens)
        assertEquals(29L, s.outputTokens)
        assertEquals(10L, s.cacheReadTokens)
        assertEquals(209L, s.totalTokens)
        val chat = s.byKind.first { it.kind == "chat" }
        assertEquals(2, chat.requests)
        assertEquals(150L, chat.inputTokens)
        assertEquals(25L, chat.outputTokens)
        // recent is newest first
        assertEquals(listOf("3", "2", "1"), s.recent.map { it.id })
    }

    @Test
    fun `missing counters stay null and do not become fabricated zeros`() {
        val r = record("x", "chat")
        assertNull(r.inputTokens)
        assertNull(r.outputTokens)
        assertNull(r.totalTokens)
        val s = UsageLedger.summarize(listOf(r))
        assertEquals(1, s.requests)
        assertEquals(0L, s.totalTokens)
        assertEquals(1, s.byKind.single().requests)
    }

    @Test
    fun `total falls back to input plus output when provider omits total`() {
        val s = UsageLedger.summarize(listOf(record("a", "chat", 12, 8), record("b", "compaction", 5, 5)))
        assertEquals(12L + 8L + 5L + 5L, s.totalTokens)
        assertEquals(10L, s.byKind.first { it.kind == "compaction" }.totalTokens)
    }

    @Test
    fun `kind labels and formatting are stable for known kinds`() {
        assertTrue(UsageLedger.kindLabel("proactive").isNotBlank())
        assertTrue(UsageLedger.kindLabel("subagent").isNotBlank())
        assertEquals("unknown_xyz", UsageLedger.kindLabel("unknown_xyz"))
        assertEquals("999", UsageLedger.formatCount(999))
        assertTrue(UsageLedger.formatCount(1500).endsWith("k"))
    }
}
