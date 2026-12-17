package me.rerere.rikkahub.data.security

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalApprovalPolicyTest {
    private fun tool(name: String, needsApproval: (JsonElement) -> Boolean): Tool = Tool(
        name = name,
        description = name,
        needsApproval = needsApproval,
        execute = { emptyList<UIMessagePart>() },
    )

    private val alwaysAsk = tool("device_tap") { true }
    private val neverAsk = tool("get_time_info") { false }
    private val conditional = tool("workspace_write_file") { arg ->
        arg is JsonPrimitive && arg.content == "outside"
    }
    private val askUser = tool(GlobalApprovalPolicy.ASK_USER_TOOL_NAME) { true }
    private val tools = listOf(alwaysAsk, neverAsk, conditional, askUser)

    @Test
    fun `follow tool keeps every tool's own decision`() {
        val applied = GlobalApprovalPolicy.apply(tools, GlobalApprovalMode.FOLLOW_TOOL)

        assertSame(tools, applied)
        assertTrue(applied.first { it.name == "device_tap" }.needsApproval(JsonPrimitive("x")))
        assertFalse(applied.first { it.name == "get_time_info" }.needsApproval(JsonPrimitive("x")))
        val write = applied.first { it.name == "workspace_write_file" }
        assertTrue(write.needsApproval(JsonPrimitive("outside")))
        assertFalse(write.needsApproval(JsonPrimitive("inside")))
    }

    @Test
    fun `review all asks for every action tool and leaves ask_user untouched`() {
        val applied = GlobalApprovalPolicy.apply(tools, GlobalApprovalMode.REVIEW_ALL)

        val byName = applied.associateBy { it.name }
        assertTrue(byName.getValue("device_tap").needsApproval(JsonPrimitive("x")))
        assertTrue(byName.getValue("get_time_info").needsApproval(JsonPrimitive("x")))
        val write = byName.getValue("workspace_write_file")
        assertTrue(write.needsApproval(JsonPrimitive("inside")))
        assertTrue(write.needsApproval(JsonPrimitive("outside")))
        // ask_user 的提问流程保持原样（不因为全局模式被改写）
        assertSame(askUser, byName.getValue(GlobalApprovalPolicy.ASK_USER_TOOL_NAME))
    }

    @Test
    fun `allow all releases every action tool and leaves ask_user untouched`() {
        val applied = GlobalApprovalPolicy.apply(tools, GlobalApprovalMode.ALLOW_ALL)

        val byName = applied.associateBy { it.name }
        assertFalse(byName.getValue("device_tap").needsApproval(JsonPrimitive("x")))
        assertFalse(byName.getValue("workspace_write_file").needsApproval(JsonPrimitive("outside")))
        // 提问不是权限：不能被全部放行绕过 HITL
        assertSame(askUser, byName.getValue(GlobalApprovalPolicy.ASK_USER_TOOL_NAME))
        assertTrue(byName.getValue(GlobalApprovalPolicy.ASK_USER_TOOL_NAME).needsApproval(JsonPrimitive("x")))
    }

    @Test
    fun `policy does not mutate the original tools`() {
        GlobalApprovalPolicy.apply(tools, GlobalApprovalMode.REVIEW_ALL)
        GlobalApprovalPolicy.apply(tools, GlobalApprovalMode.ALLOW_ALL)

        assertTrue(alwaysAsk.needsApproval(JsonPrimitive("x")))
        assertFalse(neverAsk.needsApproval(JsonPrimitive("x")))
        assertTrue(conditional.needsApproval(JsonPrimitive("outside")))
        assertFalse(conditional.needsApproval(JsonPrimitive("inside")))
        assertSame(askUser, tools.last())
    }

    @Test
    fun `ask_user is excluded even if a caller passes a non-approval definition`() {
        val synthetic = tool(GlobalApprovalPolicy.ASK_USER_TOOL_NAME) { false }

        val reviewed = GlobalApprovalPolicy.apply(listOf(synthetic), GlobalApprovalMode.REVIEW_ALL).single()
        val allowed = GlobalApprovalPolicy.apply(listOf(synthetic), GlobalApprovalMode.ALLOW_ALL).single()

        assertSame(synthetic, reviewed)
        assertSame(synthetic, allowed)
        assertFalse(reviewed.needsApproval(JsonPrimitive("x")))
    }

    @Test
    fun `stored mode parsing tolerates unknown and missing values`() {
        assertEquals(GlobalApprovalMode.FOLLOW_TOOL, GlobalApprovalMode.DEFAULT)
        assertEquals(GlobalApprovalMode.FOLLOW_TOOL, GlobalApprovalMode.fromStored(null))
        assertEquals(GlobalApprovalMode.FOLLOW_TOOL, GlobalApprovalMode.fromStored(""))
        assertEquals(GlobalApprovalMode.FOLLOW_TOOL, GlobalApprovalMode.fromStored("not-a-mode"))
        assertEquals(GlobalApprovalMode.REVIEW_ALL, GlobalApprovalMode.fromStored("REVIEW_ALL"))
        assertEquals(GlobalApprovalMode.ALLOW_ALL, GlobalApprovalMode.fromStored("ALLOW_ALL"))
        assertEquals(GlobalApprovalMode.FOLLOW_TOOL, GlobalApprovalMode.fromStored("FOLLOW_TOOL"))
    }
}
