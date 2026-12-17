package me.rerere.rikkahub.data.ai

import me.rerere.rikkahub.data.datastore.HarnessSetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GenerationLoop 数字步数上限的纯逻辑：Auto 不设上限、数字真的会在第 N 步停止。 */
class GenerationLoopStepLimitTest {

    @Test
    fun `Auto with no caller bound has no step limit`() {
        assertNull(resolveMaxSteps(HarnessSetting(), callerMaxSteps = 0))
        assertFalse(stepLimitReached(stepIndex = 0, maxSteps = null))
        assertFalse(stepLimitReached(stepIndex = 100_000, maxSteps = null))
    }

    @Test
    fun `caller bound still applies when harness is Auto`() {
        // MemoryConsolidator 这类内部调用仍可用 maxSteps 兜底；Auto 的聊天主循环不传（0）。
        assertEquals(32, resolveMaxSteps(HarnessSetting(), callerMaxSteps = 32))
    }

    @Test
    fun `explicit numeric harness value wins and stops at N`() {
        val harness = HarnessSetting(maxSteps = 3)
        assertEquals(3, resolveMaxSteps(harness, callerMaxSteps = 0))
        assertEquals(3, resolveMaxSteps(harness, callerMaxSteps = 32))
        assertFalse(stepLimitReached(stepIndex = 0, maxSteps = 3))
        assertFalse(stepLimitReached(stepIndex = 2, maxSteps = 3))
        assertTrue(stepLimitReached(stepIndex = 3, maxSteps = 3))
    }

    @Test
    fun `large numeric step limits are not clamped`() {
        val harness = HarnessSetting(maxSteps = 1_000_000)
        assertEquals(1_000_000, resolveMaxSteps(harness, callerMaxSteps = 0))
        assertFalse(stepLimitReached(stepIndex = 999_999, maxSteps = 1_000_000))
        assertTrue(stepLimitReached(stepIndex = 1_000_000, maxSteps = 1_000_000))
    }
}
