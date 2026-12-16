package me.rerere.rikkahub.data.ai.subagent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SubagentRegistryTest {
    @Before
    fun setUp() = SubagentRegistry.resetForTests()

    @After
    fun tearDown() = SubagentRegistry.resetForTests()

    @Test
    fun `register and complete update active and background counts`() {
        val fg = SubagentRegistry.register("fg", "read a", "reader", background = false, depth = 1, parentConversationId = null)
        val bg = SubagentRegistry.register("bg", "search b", "searcher", background = true, depth = 1, parentConversationId = null)
        assertEquals(SubagentStatus.RUNNING, fg.status)
        assertEquals(SubagentStatus.RUNNING, bg.status)
        assertEquals(2, SubagentRegistry.snapshot().size)

        SubagentRegistry.complete("fg", "A result")
        assertEquals(SubagentStatus.DONE, SubagentRegistry.get("fg")?.status)
        assertEquals("A result", SubagentRegistry.get("fg")?.result)
        assertEquals(SubagentStatus.RUNNING, SubagentRegistry.get("bg")?.status)

        SubagentRegistry.complete("bg", "B result")
        assertEquals(2, SubagentRegistry.snapshot().count { it.status == SubagentStatus.DONE })
        assertEquals("B result", SubagentRegistry.get("bg")?.result)
    }

    @Test
    fun `unknown id is null and completing twice is idempotent`() {
        assertEquals(null, SubagentRegistry.get("missing"))
        SubagentRegistry.register("one", "task", "t", background = false, depth = 1, parentConversationId = null)
        SubagentRegistry.complete("one", "first")
        SubagentRegistry.complete("one", "second")
        assertEquals("first", SubagentRegistry.get("one")?.result)
    }

    @Test
    fun `failure records error and cancelled state is final`() {
        SubagentRegistry.register("bad", "task", "t", background = false, depth = 1, parentConversationId = null)
        SubagentRegistry.fail("bad", IllegalStateException("boom"))
        assertEquals(SubagentStatus.FAILED, SubagentRegistry.get("bad")?.status)
        assertEquals("boom", SubagentRegistry.get("bad")?.error)

        SubagentRegistry.register("cancel", "task", "t", background = true, depth = 1, parentConversationId = null)
        SubagentRegistry.markCancelled("cancel")
        assertEquals(SubagentStatus.CANCELLED, SubagentRegistry.get("cancel")?.status)
        assertTrue(SubagentRegistry.snapshot().all { it.status != SubagentStatus.RUNNING })
    }

    @Test
    fun `reset clears runs`() {
        SubagentRegistry.register("x", "task", "t", background = false, depth = 1, parentConversationId = null)
        assertFalse(SubagentRegistry.snapshot().isEmpty())
        SubagentRegistry.resetForTests()
        assertTrue(SubagentRegistry.snapshot().isEmpty())
    }
}
