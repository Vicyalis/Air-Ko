package me.rerere.ai.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolConcurrencyTest {
    private fun tool(name: String, safe: Boolean = false) = Tool(
        name = name,
        description = "test",
        concurrencySafe = safe,
        execute = { emptyList() },
    )

    @Test
    fun `tools default to sequential execution`() {
        assertFalse(tool("workspace_shell").concurrencySafe)
    }

    @Test
    fun `read only tools can be marked concurrency safe`() {
        assertTrue(tool("workspace_read_file", safe = true).concurrencySafe)
        // copy 保留并发标记（工具工厂常用 copy 覆盖审批逻辑）
        assertTrue(tool("workspace_read_file", safe = true).copy(description = "x").concurrencySafe)
    }
}
