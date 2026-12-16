package me.rerere.rikkahub.service

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 24 的第一刀：带未执行工具的 assistant 消息改为"封存"而不是删除；
 * Pending / Approved / Denied / Answered 节点保持原样交给审批与整批执行。
 */
class InterruptedToolSealTest {
    private fun tool(
        id: String,
        state: ToolApprovalState = ToolApprovalState.Auto,
        executed: Boolean = false,
    ) = UIMessagePart.Tool(
        toolCallId = id,
        toolName = "tool_$id",
        input = """{"id":"$id"}""",
        output = if (executed) listOf(UIMessagePart.Text("original-$id")) else emptyList(),
        approvalState = state,
    )

    private fun assistant(vararg parts: UIMessagePart) = UIMessage(
        role = MessageRole.ASSISTANT,
        parts = parts.toList(),
    )

    private fun node(vararg parts: UIMessagePart) = MessageNode.of(assistant(*parts))

    @Test
    fun `assistant text reasoning and attachments survive seal`() {
        val message = assistant(
            UIMessagePart.Reasoning("thinking...", finishedAt = null),
            UIMessagePart.Text("已生成正文，不能丢"),
            UIMessagePart.Image(url = "https://example.com/a.png"),
            tool("call1"),
        )
        val originalNode = MessageNode.of(message)

        val result = listOf(originalNode).sealInterruptedAssistants()

        assertTrue(result.changed)
        assertEquals(listOf("call1"), result.sealedToolCallIds)
        assertEquals(listOf(0), result.sealedNodeIndices)
        val sealedNode = result.nodes.single()
        assertEquals(originalNode.id, sealedNode.id)
        assertEquals(originalNode.selectIndex, sealedNode.selectIndex)
        assertEquals(1, sealedNode.messages.size)
        val sealed = sealedNode.currentMessage
        assertEquals(message.id, sealed.id)
        assertEquals(4, sealed.parts.size)
        assertEquals("thinking...", (sealed.parts[0] as UIMessagePart.Reasoning).reasoning)
        assertNotNull("reasoning should be finished", (sealed.parts[0] as UIMessagePart.Reasoning).finishedAt)
        assertEquals("已生成正文，不能丢", (sealed.parts[1] as UIMessagePart.Text).text)
        assertEquals("https://example.com/a.png", (sealed.parts[2] as UIMessagePart.Image).url)
        val sealedTool = sealed.parts[3] as UIMessagePart.Tool
        assertEquals("call1", sealedTool.toolCallId)
        assertTrue(sealedTool.isExecuted)
        val output = (sealedTool.output.single() as UIMessagePart.Text).text
        assertTrue(output.contains("\"status\":\"cancelled\""))
        assertTrue(output.contains("Interrupted before tool execution"))
        assertEquals(INTERRUPTED_TOOL_OUTPUT_JSON, output)
        assertNotNull(sealed.finishedAt)
        // 重放给 provider 时所有 tool 都有结果
        assertTrue(sealed.getTools().all { it.isExecuted })
    }

    @Test
    fun `approved denied and answered tools are preserved for approval resume`() {
        val states = listOf(
            ToolApprovalState.Approved,
            ToolApprovalState.Denied("no"),
            ToolApprovalState.Answered("answer"),
        )
        states.forEach { state ->
            val original = listOf(node(tool("call", state)))

            val result = original.sealInterruptedAssistants()

            assertFalse("$state must not be sealed", result.changed)
            assertEquals(original, result.nodes)
            val preserved = result.nodes.single().currentMessage.getTools().single()
            assertFalse(preserved.isExecuted)
            assertEquals(state, preserved.approvalState)
        }
    }

    @Test
    fun `pending tool and mixed pending batch are preserved for wait for approval`() {
        val pendingOnly = listOf(node(UIMessagePart.Text("body"), tool("p", ToolApprovalState.Pending)))
        var result = pendingOnly.sealInterruptedAssistants()
        assertFalse(result.changed)
        assertEquals(pendingOnly, result.nodes)
        assertTrue(result.nodes.single().currentMessage.getTools().single().isPending)

        // A1.4：同批 [Pending, Auto] 整批等待；封存不能把 Pending 抹掉或提前把 Auto 标成已执行
        val mixed = listOf(
            node(tool("p", ToolApprovalState.Pending), tool("auto"))
        )
        result = mixed.sealInterruptedAssistants()
        assertFalse(result.changed)
        assertEquals(mixed, result.nodes)
        val tools = result.nodes.single().currentMessage.getTools()
        assertTrue(tools[0].isPending)
        assertTrue(tools[1].approvalState is ToolApprovalState.Auto)
        assertFalse(tools[1].isExecuted)
    }

    @Test
    fun `only unexecuted auto tools are sealed while executed tools stay untouched`() {
        val done = tool("done", executed = true)
        val interrupted = tool("next")
        val result = listOf(node(done, interrupted)).sealInterruptedAssistants()

        assertEquals(listOf("next"), result.sealedToolCallIds)
        val tools = result.nodes.single().currentMessage.getTools()
        assertEquals(done, tools[0])
        assertEquals("original-done", (tools[0].output.single() as UIMessagePart.Text).text)
        assertTrue(tools[1].isExecuted)
        assertEquals(INTERRUPTED_TOOL_OUTPUT_JSON, (tools[1].output.single() as UIMessagePart.Text).text)
    }

    @Test
    fun `seal is idempotent and sealed tools are not processed again`() {
        val first = listOf(node(UIMessagePart.Text("text"), tool("call"))).sealInterruptedAssistants()
        assertTrue(first.changed)

        val second = first.nodes.sealInterruptedAssistants()

        assertFalse(second.changed)
        assertEquals(first.nodes, second.nodes)
        assertTrue(second.sealedToolCallIds.isEmpty())
    }

    @Test
    fun `multiple nodes are sealed in place without dropping any node or changing order`() {
        val userNode = MessageNode.of(UIMessage.user("hello"))
        val textNode = node(UIMessagePart.Text("第一段正文"), tool("t1"))
        val approvedNode = node(tool("t2", ToolApprovalState.Approved))
        val multiNode = node(UIMessagePart.Text("第二段正文"), tool("t3"), tool("t4"))
        val original = listOf(userNode, textNode, approvedNode, multiNode)

        val result = original.sealInterruptedAssistants()

        assertEquals(original.size, result.nodes.size)
        assertEquals(listOf(1, 3), result.sealedNodeIndices)
        assertEquals(listOf("t1", "t3", "t4"), result.sealedToolCallIds)
        assertEquals(userNode, result.nodes[0])
        assertEquals(approvedNode, result.nodes[2])
        assertEquals("第一段正文", (result.nodes[1].currentMessage.parts[0] as UIMessagePart.Text).text)
        assertEquals("第二段正文", (result.nodes[3].currentMessage.parts[0] as UIMessagePart.Text).text)
        assertTrue(result.nodes[1].currentMessage.getTools().all { it.isExecuted })
        assertTrue(result.nodes[3].currentMessage.getTools().all { it.isExecuted })
        // 所有节点 selectIndex 不变，消息条数不变
        assertEquals(original.map { it.selectIndex }, result.nodes.map { it.selectIndex })
        assertEquals(original.map { it.messages.size }, result.nodes.map { it.messages.size })
    }

    @Test
    fun `only the selected branch message is sealed`() {
        val otherBranch = assistant(tool("old"))
        val selected = assistant(UIMessagePart.Text("selected branch"), tool("new"))
        val originalNode = MessageNode(messages = listOf(otherBranch, selected), selectIndex = 1)

        val result = listOf(originalNode).sealInterruptedAssistants()

        val updated = result.nodes.single()
        assertEquals(1, updated.selectIndex)
        assertEquals(otherBranch, updated.messages[0])
        assertEquals("selected branch", (updated.messages[1].parts[0] as UIMessagePart.Text).text)
        assertTrue(updated.messages[1].getTools().single().isExecuted)
        assertEquals(listOf("new"), result.sealedToolCallIds)
    }

    @Test
    fun `nodes without tools or with only executed tools are untouched`() {
        val plain = MessageNode.of(UIMessage.user("hi"))
        val executed = node(tool("done", executed = true), UIMessagePart.Text("answer"))
        val original = listOf(plain, executed)

        val result = original.sealInterruptedAssistants()

        assertFalse(result.changed)
        assertEquals(original, result.nodes)
        assertTrue(result.sealedToolCallIds.isEmpty())
        assertTrue(result.sealedNodeIndices.isEmpty())
    }
}
