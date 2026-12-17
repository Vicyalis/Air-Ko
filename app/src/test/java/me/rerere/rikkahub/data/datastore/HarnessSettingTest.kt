package me.rerere.rikkahub.data.datastore

import kotlinx.serialization.json.Json
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessSettingTest {

    @Test
    fun `defaults keep old effective behaviour through Auto semantics`() {
        val harness = HarnessSetting()

        // Auto：不限步数、按模型自动推导预算；旧默认 32KB 工具输出、3 次重试、1 层/8 个不变。
        assertNull(harness.maxStepsLimit)
        assertNull(harness.contextBudgetOverride)
        assertEquals(32 * 1024, harness.toolOutputLimitChars)
        assertEquals(3, harness.effectiveNetworkRetries)
        assertEquals(1, harness.effectiveSubagentMaxDepth)
        assertEquals(8, harness.effectiveSubagentMaxActive)
        // 旧总开关默认关闭也不再是门槛。
        assertEquals(false, harness.customEnabled)
    }

    @Test
    fun `numeric values are honoured without the old upper clamps`() {
        val harness = HarnessSetting(
            maxSteps = 1_000_000,
            toolOutputKb = 300,
            networkRetries = 12,
            contextTokenBudget = 400_000,
            subagentMaxDepth = 20,
            subagentMaxActive = 64,
        )

        assertEquals(1_000_000, harness.maxStepsLimit)
        assertEquals(400_000, harness.contextBudgetOverride)
        assertEquals(300 * 1024, harness.toolOutputLimitChars)
        assertEquals(12, harness.effectiveNetworkRetries)
        assertEquals(20, harness.effectiveSubagentMaxDepth)
        assertEquals(64, harness.effectiveSubagentMaxActive)
    }

    @Test
    fun `numeric values work even when the legacy custom switch is off`() {
        val harness = HarnessSetting(
            customEnabled = false,
            maxSteps = 7,
            toolOutputKb = 128,
            networkRetries = 9,
            contextTokenBudget = 12_288,
            subagentMaxDepth = 3,
            subagentMaxActive = 12,
        )

        assertEquals(7, harness.maxStepsLimit)
        assertEquals(128 * 1024, harness.toolOutputLimitChars)
        assertEquals(9, harness.effectiveNetworkRetries)
        assertEquals(12_288, harness.contextBudgetOverride)
        assertEquals(3, harness.effectiveSubagentMaxDepth)
        assertEquals(12, harness.effectiveSubagentMaxActive)
    }

    @Test
    fun `Auto sentinels resolve to defaults and explicit zeroes still disable`() {
        val harness = HarnessSetting(
            maxSteps = 0,
            toolOutputKb = 0,
            networkRetries = HarnessSetting.AUTO,
            contextTokenBudget = 0,
            subagentMaxDepth = HarnessSetting.AUTO,
            subagentMaxActive = HarnessSetting.AUTO,
        )
        assertNull(harness.maxStepsLimit)
        assertNull(harness.toolOutputLimitChars)
        assertEquals(3, harness.effectiveNetworkRetries)
        assertNull(harness.contextBudgetOverride)
        assertEquals(1, harness.effectiveSubagentMaxDepth)
        assertEquals(8, harness.effectiveSubagentMaxActive)

        val disabled = HarnessSetting(
            networkRetries = 0,
            subagentMaxDepth = 0,
            subagentMaxActive = 0,
        )
        assertEquals(0, disabled.effectiveNetworkRetries)
        assertEquals(0, disabled.effectiveSubagentMaxDepth)
        assertEquals(0, disabled.effectiveSubagentMaxActive)
    }

    @Test
    fun `context budget keeps a 256 floor but has no upper clamp`() {
        assertEquals(256, HarnessSetting(contextTokenBudget = 100).contextBudgetOverride)
        assertEquals(256, HarnessSetting(contextTokenBudget = 256).contextBudgetOverride)
        assertEquals(500_000, HarnessSetting(contextTokenBudget = 500_000).contextBudgetOverride)
        // 极大值也不溢出成负数
        assertEquals(2_000_000_000, HarnessSetting(contextTokenBudget = 2_000_000_000).contextBudgetOverride)
        // 巨大工具输出 KB 不会让字符上限溢出
        assertEquals(Int.MAX_VALUE, HarnessSetting(toolOutputKb = 10_000_000).toolOutputLimitChars)
    }

    @Test
    fun `new format round trips all fields and marks its version`() {
        val original = HarnessSetting(
            customEnabled = true,
            maxSteps = 64,
            toolOutputKb = 0,
            networkRetries = 11,
            contextTokenBudget = 70_000,
            subagentMaxDepth = 5,
            subagentMaxActive = 40,
            vectorMemoryEnabled = true,
        )

        val encoded = JsonInstant.encodeToString(HarnessSetting.serializer(), original)
        assertTrue(encoded.contains("\"format\":2"))
        assertEquals(original, JsonInstant.decodeFromString(HarnessSetting.serializer(), encoded))
    }

    @Test
    fun `legacy format ignores stale maxSteps but keeps other old values`() {
        val legacy = """
            {"customEnabled":true,"maxSteps":32,"toolOutputKb":32,"networkRetries":3,
             "contextTokenBudget":0,"subagentMaxDepth":1,"subagentMaxActive":8,"vectorMemoryEnabled":false}
        """.trimIndent()
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString(HarnessSetting.serializer(), legacy)

        // W3 起旧 maxSteps 已被忽略：升级后必须仍是无上限，而不是 32 步硬截断。
        assertNull(decoded.maxStepsLimit)
        assertEquals(32, decoded.toolOutputKb)
        assertEquals(3, decoded.effectiveNetworkRetries)
        assertNull(decoded.contextBudgetOverride)
        assertEquals(1, decoded.effectiveSubagentMaxDepth)
        assertEquals(8, decoded.effectiveSubagentMaxActive)
        // 旧配置里的自定义值（非默认）继续生效。
        val legacyCustom = """
            {"customEnabled":true,"maxSteps":256,"toolOutputKb":128,"networkRetries":0,
             "contextTokenBudget":4096,"subagentMaxDepth":3,"subagentMaxActive":12,"vectorMemoryEnabled":true}
        """.trimIndent()
        val custom = Json { ignoreUnknownKeys = true }.decodeFromString(HarnessSetting.serializer(), legacyCustom)
        assertNull(custom.maxStepsLimit)
        assertEquals(128 * 1024, custom.toolOutputLimitChars)
        assertEquals(0, custom.effectiveNetworkRetries)
        assertEquals(4096, custom.contextBudgetOverride)
        assertEquals(3, custom.effectiveSubagentMaxDepth)
        assertEquals(12, custom.effectiveSubagentMaxActive)
        assertEquals(true, custom.vectorMemoryEnabled)
    }

    @Test
    fun `new format honours numeric maxSteps`() {
        val encoded = JsonInstant.encodeToString(HarnessSetting.serializer(), HarnessSetting(maxSteps = 64))
        val decoded = JsonInstant.decodeFromString(HarnessSetting.serializer(), encoded)
        assertEquals(64, decoded.maxStepsLimit)
    }
}
