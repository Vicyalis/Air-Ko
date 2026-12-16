package me.rerere.rikkahub.service

import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.finishPendingTools
import me.rerere.rikkahub.data.model.MessageNode

/**
 * 被中断、已无法恢复执行的工具写回的结构化结果（与旧 cancelToolByUser 的 JSON 形状一致）。
 * 作为 tool 的 output 写回后 `isExecuted == true`，下一轮请求可以合法地把
 * "模型发起的 tool call + 取消结果" 一起重放给供应商，而不再删除整条助手消息。
 */
const val INTERRUPTED_TOOL_OUTPUT_JSON =
    """{"status":"cancelled","error":"Interrupted before tool execution; not executed."}"""

/**
 * W1 止血（24）：节点当前消息是否需要"封存"。
 *
 * 需要封存 = 存在未执行工具，且其中没有任何：
 * - `Pending`：正在等用户审批（与 A1.4 的 WaitForApproval 一致，必须保持原样等待）；
 * - `canResumeExecution`：Approved / Denied / Answered，用户已处理、等待审批恢复逻辑执行。
 *
 * 后两类节点保持原样，不封存、不删除，避免把审批结果/待审批状态抹掉。
 * 节点没有有效 currentMessage 时也保持原样（由 ChatService 的无效节点清理兜底）。
 */
fun MessageNode.needsInterruptedToolSeal(): Boolean {
    val message = messages.getOrNull(selectIndex) ?: return false
    val unexecuted = message.getTools().filter { !it.isExecuted }
    if (unexecuted.isEmpty()) return false
    return unexecuted.none { tool ->
        tool.approvalState is ToolApprovalState.Pending || tool.canResumeExecution
    }
}

/**
 * 给当前消息中所有未执行工具写回 cancelled error output，使其 `isExecuted=true`。
 * 保留消息正文、推理、附件与 parts 顺序，不删除消息、不改 `selectIndex`；重复调用幂等
 * （已有 output 的工具不再被 `finishPendingTools` 选中）。
 */
fun MessageNode.sealInterruptedTools(): MessageNode {
    if (!needsInterruptedToolSeal()) return this
    val message = currentMessage
    val sealed = message.finishPendingTools { tool ->
        tool.copy(output = listOf(UIMessagePart.Text(INTERRUPTED_TOOL_OUTPUT_JSON)))
    }
    return copy(
        messages = messages.map { msg -> if (msg.id == message.id) sealed else msg }
    )
}

/** 封存结果：处理后节点 + 被写回结果的 toolCallId / 节点下标（供日志与诊断）。 */
data class ToolSealResult(
    val nodes: List<MessageNode>,
    val sealedToolCallIds: List<String>,
    val sealedNodeIndices: List<Int>,
) {
    val changed: Boolean get() = sealedToolCallIds.isNotEmpty()
}

/**
 * 对所有消息节点执行封存（幂等）：
 * - 只处理"无 Pending、无可恢复工具"且含未执行工具的节点；
 * - 不删除节点、不改 selectIndex、不触碰其它候选消息；
 * - 原文/推理/附件/历史位置全部保留，只给未执行工具补 error output。
 */
fun List<MessageNode>.sealInterruptedAssistants(): ToolSealResult {
    val ids = mutableListOf<String>()
    val indices = mutableListOf<Int>()
    val nodes = mapIndexed { index, node ->
        if (!node.needsInterruptedToolSeal()) return@mapIndexed node
        ids += node.currentMessage.getTools().filter { !it.isExecuted }.map { it.toolCallId }
        indices += index
        node.sealInterruptedTools()
    }
    return ToolSealResult(nodes = nodes, sealedToolCallIds = ids, sealedNodeIndices = indices)
}
