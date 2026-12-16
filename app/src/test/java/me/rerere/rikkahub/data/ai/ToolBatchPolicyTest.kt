package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.Json
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolBatchPolicyTest {
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    private fun tool(
        id: String,
        state: ToolApprovalState = ToolApprovalState.Auto,
        name: String = "tool_$id",
    ) = UIMessagePart.Tool(
        toolCallId = id,
        toolName = name,
        input = """{"id":"$id"}""",
        output = emptyList(),
        approvalState = state,
    )

    private fun assistantMessage(vararg parts: UIMessagePart) = UIMessage(
        role = me.rerere.ai.core.MessageRole.ASSISTANT,
        parts = parts.toList(),
    )

    @Test
    fun `no unexecuted tools means continue generation`() {
        assertEquals(ToolBatchDecision.ContinueGeneration, decideToolBatch(emptyList()) { true })
        val executed = tool("done").copy(output = listOf(UIMessagePart.Text("ok")))
        // 已执行工具不属于本批未执行工具：即使误传也应被忽略
        assertEquals(ToolBatchDecision.ContinueGeneration, decideToolBatch(listOf(executed)) { true })
    }

    @Test
    fun `mixed batch with one tool needing approval waits entirely`() {
        val batch = listOf(tool("approval"), tool("auto"))

        val decision = decideToolBatch(batch) { it.toolCallId == "approval" }

        assertTrue(decision is ToolBatchDecision.WaitForApproval)
        decision as ToolBatchDecision.WaitForApproval
        assertEquals(listOf("approval", "auto"), decision.updatedTools.map { it.toolCallId })
        assertTrue(decision.updatedTools[0].approvalState is ToolApprovalState.Pending)
        // 同批 Auto 工具保持 Auto，但整批都不执行
        assertTrue(decision.updatedTools[1].approvalState is ToolApprovalState.Auto)
    }

    @Test
    fun `no approval needed runs the whole batch in original order`() {
        val batch = listOf(tool("c"), tool("a"), tool("b"))

        val decision = decideToolBatch(batch) { false }

        assertEquals(ToolBatchDecision.Execute(batch), decision)
        assertEquals(listOf("c", "a", "b"), (decision as ToolBatchDecision.Execute).tools.map { it.toolCallId })
    }

    @Test
    fun `mixed batch denied still executes auto tool after the denial`() {
        val batch = listOf(tool("a", ToolApprovalState.Denied("no thanks")), tool("b"))

        val decision = decideToolBatch(batch) { t ->
            if (t.toolCallId == "a") error("needsApproval must not be called for already handled tools")
            false
        }

        assertEquals(batch, (decision as ToolBatchDecision.Execute).tools)

        val plan = planToolBatchExecution(decision.tools, json)
        assertEquals(listOf("b"), plan.executableTools.map { it.toolCallId })
        assertEquals(listOf("a"), plan.immediateResults.map { it.toolCallId })
        assertTrue(plan.pendingTools.isEmpty())
        val denied = plan.immediateResults.single()
        assertTrue(denied.isExecuted)
        assertTrue(denied.output.single().let { it as UIMessagePart.Text }.text.contains("no thanks"))
        assertTrue(denied.output.single().let { it as UIMessagePart.Text }.text.contains("\"error\""))
    }

    @Test
    fun `mixed batch with answered ask_user uses answer and still runs auto tool`() {
        val batch = listOf(tool("ask", ToolApprovalState.Answered("yes, proceed")), tool("auto"))

        val decision = decideToolBatch(batch) { false }

        assertEquals(batch, (decision as ToolBatchDecision.Execute).tools)
        val plan = planToolBatchExecution(decision.tools, json)
        assertEquals(listOf("auto"), plan.executableTools.map { it.toolCallId })
        assertEquals("yes, proceed", (plan.immediateResults.single().output.single() as UIMessagePart.Text).text)
    }

    @Test
    fun `two pending tools wait until both are handled`() {
        val batch = listOf(
            tool("a", ToolApprovalState.Approved),
            tool("b", ToolApprovalState.Pending),
        )

        // 只批准了 a：仍有 b 在等审批，整批不执行
        val waiting = decideToolBatch(batch) { false }
        assertTrue(waiting is ToolBatchDecision.WaitForApproval)

        // 两个都处理完（a 批准、b 拒绝）：整批按原顺序执行
        val handled = listOf(
            tool("a", ToolApprovalState.Approved),
            tool("b", ToolApprovalState.Denied("")),
        )
        val decision = decideToolBatch(handled) { false }
        assertEquals(listOf("a", "b"), (decision as ToolBatchDecision.Execute).tools.map { it.toolCallId })
        val plan = planToolBatchExecution(decision.tools, json)
        assertEquals(listOf("a"), plan.executableTools.map { it.toolCallId })
        assertEquals(listOf("b"), plan.immediateResults.map { it.toolCallId })
    }

    @Test
    fun `pending tools are never executed and keep waiting`() {
        val pending = tool("a", ToolApprovalState.Pending)
        val decision = decideToolBatch(listOf(pending)) { false }

        assertTrue(decision is ToolBatchDecision.WaitForApproval)
        decision as ToolBatchDecision.WaitForApproval
        assertEquals(listOf(pending), decision.updatedTools)

        val plan = planToolBatchExecution(decision.updatedTools, json)
        assertTrue(plan.executableTools.isEmpty())
        assertTrue(plan.immediateResults.isEmpty())
        assertEquals(listOf(pending), plan.pendingTools)
    }

    @Test
    fun `needs approval only applies to auto state`() {
        val batch = listOf(
            tool("approved", ToolApprovalState.Approved),
            tool("denied", ToolApprovalState.Denied("no")),
            tool("answered", ToolApprovalState.Answered("done")),
        )
        var queried = 0

        val decision = decideToolBatch(batch) {
            queried++
            true
        }

        assertEquals(0, queried)
        assertEquals(batch, (decision as ToolBatchDecision.Execute).tools)
    }

    @Test
    fun `execute deduplicates tool call ids`() {
        val batch = listOf(tool("a"), tool("a"), tool("b"))

        val decision = decideToolBatch(batch) { false } as ToolBatchDecision.Execute

        assertEquals(listOf("a", "b"), decision.tools.map { it.toolCallId })
        val plan = planToolBatchExecution(decision.tools, json)
        assertEquals(listOf("a", "b"), (plan.immediateResults + plan.executableTools).map { it.toolCallId })
    }

    @Test
    fun `batches wait before approval and execute each tool exactly once in order after approval`() {
        // 模拟 GenerationLoop 的一轮混合工具批：[需审批, Auto]
        var message = assistantMessage(
            UIMessagePart.Text("thinking..."),
            tool("approval"),
            tool("auto"),
        )
        val executed = mutableListOf<String>()
        val needsApproval = { t: UIMessagePart.Tool -> t.toolCallId == "approval" }

        // step 1: 生成后决策 → 等待审批，不执行任何工具
        val first = decideToolBatch(message.getTools().filter { !it.isExecuted }, needsApproval)
        assertTrue(first is ToolBatchDecision.WaitForApproval)
        message = listOf(message).withToolBatchStates((first as ToolBatchDecision.WaitForApproval).updatedTools).single()
        assertEquals(
            listOf(ToolApprovalState.Pending, ToolApprovalState.Auto),
            message.getTools().map { it.approvalState },
        )
        assertTrue(executed.isEmpty())
        assertTrue(message.getTools().none { it.isExecuted })
        // 文本 part 原样保留
        assertEquals("thinking...", (message.parts.first() as UIMessagePart.Text).text)

        // step 2: 用户批准 approval；恢复时没有 Pending → 整批按原顺序执行一次
        message = listOf(message).withToolBatchStates(
            message.getTools().map { t ->
                if (t.toolCallId == "approval") t.copy(approvalState = ToolApprovalState.Approved) else t
            }
        ).single()
        val second = decideToolBatch(message.getTools().filter { !it.isExecuted }, needsApproval)
        val batch = (second as ToolBatchDecision.Execute).tools
        assertEquals(listOf("approval", "auto"), batch.map { it.toolCallId })
        val plan = planToolBatchExecution(batch, json)
        assertTrue(plan.immediateResults.isEmpty())
        plan.executableTools.forEach { t ->
            executed += t.toolCallId
            val result = t.copy(output = listOf(UIMessagePart.Text("result-of-${t.toolCallId}")))
            message = listOf(message).withToolBatchResults(listOf(result)).single()
        }
        assertEquals(listOf("approval", "auto"), executed)
        assertEquals(listOf("approval", "auto"), message.getTools().map { it.toolCallId })
        assertTrue(message.getTools().all { it.isExecuted })
        assertEquals("result-of-approval", (message.getTools()[0].output.single() as UIMessagePart.Text).text)
        assertEquals("result-of-auto", (message.getTools()[1].output.single() as UIMessagePart.Text).text)

        // step 3: 结果已写回，不会再次被选中执行
        val third = decideToolBatch(message.getTools().filter { !it.isExecuted }, needsApproval)
        assertEquals(ToolBatchDecision.ContinueGeneration, third)
        assertEquals(listOf("approval", "auto"), executed)
    }

    @Test
    fun `denied mixed batch simulates error result and auto execution in order`() {
        val message = assistantMessage(
            tool("approval"),
            tool("auto"),
        )
        val deniedMessage = listOf(message).withToolBatchStates(
            listOf(
                tool("approval", ToolApprovalState.Denied("user said no")),
                tool("auto"),
            )
        ).single()

        val decision = decideToolBatch(deniedMessage.getTools()) { false }
        val plan = planToolBatchExecution((decision as ToolBatchDecision.Execute).tools, json)

        assertEquals(listOf("auto"), plan.executableTools.map { it.toolCallId })
        val errorText = (plan.immediateResults.single().output.single() as UIMessagePart.Text).text
        assertTrue(errorText.contains("Tool execution denied by user"))
        assertTrue(errorText.contains("user said no"))
        assertTrue(plan.immediateResults.single().isExecuted)

        // 写回拒绝结果与 Auto 执行结果后整批完成
        val autoResult = plan.executableTools.single().copy(output = listOf(UIMessagePart.Text("auto done")))
        val finalMessage = listOf(deniedMessage).withToolBatchResults(plan.immediateResults + autoResult).single()
        assertTrue(finalMessage.getTools().all { it.isExecuted })
        assertEquals(listOf("approval", "auto"), finalMessage.getTools().map { it.toolCallId })
        assertTrue(finalMessage.getTools()[0].output.single().let { it as UIMessagePart.Text }.text.contains("user said no"))
        assertEquals("auto done", (finalMessage.getTools()[1].output.single() as UIMessagePart.Text).text)
    }

    @Test
    fun `already executed tools are not overwritten or re-run`() {
        val executedTool = tool("done").copy(output = listOf(UIMessagePart.Text("original")))
        val messages = listOf(assistantMessage(executedTool, tool("next")))

        val updated = messages.withToolBatchResults(
            listOf(
                executedTool.copy(output = listOf(UIMessagePart.Text("should not overwrite"))),
                tool("next").copy(output = listOf(UIMessagePart.Text("next result"))),
            )
        )

        val tools = updated.single().getTools()
        assertEquals("original", (tools[0].output.single() as UIMessagePart.Text).text)
        assertEquals("next result", (tools[1].output.single() as UIMessagePart.Text).text)
        assertFalse(decideToolBatch(tools.filter { !it.isExecuted }) { true } is ToolBatchDecision.WaitForApproval)
    }

    @Test
    fun `withToolBatchStates preserves unrelated parts and does not touch already executed tools`() {
        val done = tool("done").copy(output = listOf(UIMessagePart.Text("kept")))
        val message = assistantMessage(
            UIMessagePart.Reasoning("reasoning"),
            UIMessagePart.Text("body"),
            done,
            tool("waiting"),
        )

        val updated = listOf(message).withToolBatchStates(
            listOf(tool("waiting", ToolApprovalState.Pending))
        ).single()

        assertEquals(4, updated.parts.size)
        assertEquals(message.parts[0], updated.parts[0])
        assertEquals(message.parts[1], updated.parts[1])
        assertEquals(done, updated.parts[2])
        assertTrue((updated.parts[3] as UIMessagePart.Tool).approvalState is ToolApprovalState.Pending)
    }
}
