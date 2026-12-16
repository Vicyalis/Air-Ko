package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

/**
 * 同轮工具批的处置决策。
 *
 * "工具批" = 最后一个 assistant 消息里全部未执行（`!isExecuted`）的 Tool parts，
 * 按模型给出的原始顺序。同轮并排发出的工具可能互相依赖（先读 A 再写 B），
 * 因此整批作为一个最小执行单元：批内只要还有工具等审批，整批都不执行；
 * 全部有结果后按原顺序各执行一次。
 */
sealed interface ToolBatchDecision {
    /**
     * 批内仍有工具等审批：原有 Pending，或本次判定 `Auto && needsApproval` 新转为 Pending。
     * [updatedTools] 为转 Pending 后的整批工具（顺序不变），需写回消息；批内 Auto 工具也不提前执行。
     */
    data class WaitForApproval(val updatedTools: List<UIMessagePart.Tool>) : ToolBatchDecision

    /**
     * 没有任何 Pending：返回整批未执行工具（含 Auto / Approved / Denied / Answered），
     * 按 parts 原始顺序，`toolCallId` 去重（每个 callId 至多执行一次）。
     */
    data class Execute(val tools: List<UIMessagePart.Tool>) : ToolBatchDecision

    /** 没有未执行工具：进入下一次模型请求或结束生成。 */
    data object ContinueGeneration : ToolBatchDecision
}

/**
 * 纯决策函数：给定最后一个 assistant 消息中未执行的工具（parts 原始顺序）和每个工具是否需要审批，
 * 决定整批等待、整批执行还是继续生成。
 *
 * - 只对 `Auto` 状态查询 [needsApproval]；`Approved` / `Denied` / `Answered` / `Pending`
 *   都是用户已处理或正在处理的状态，不会被改回 Pending。
 * - 只要有任意 Pending（含新转的），返回 [ToolBatchDecision.WaitForApproval]，不执行任何工具。
 * - 没有 Pending 且有未执行工具时，返回全部未执行工具，保持原始顺序。
 */
fun decideToolBatch(
    unexecutedTools: List<UIMessagePart.Tool>,
    needsApproval: (UIMessagePart.Tool) -> Boolean,
): ToolBatchDecision {
    val pending = unexecutedTools.filter { !it.isExecuted }
    if (pending.isEmpty()) return ToolBatchDecision.ContinueGeneration

    val normalized = pending.map { tool ->
        when (tool.approvalState) {
            is ToolApprovalState.Auto -> {
                if (needsApproval(tool)) {
                    tool.copy(approvalState = ToolApprovalState.Pending)
                } else {
                    tool
                }
            }

            else -> tool
        }
    }
    if (normalized.any { it.approvalState is ToolApprovalState.Pending }) {
        return ToolBatchDecision.WaitForApproval(normalized)
    }
    return ToolBatchDecision.Execute(normalized.distinctBy { it.toolCallId })
}

/**
 * 把 [decideToolBatch] 返回的整批工具状态写回最后一条消息：
 * 只按顺序替换其中未执行的 Tool parts，已执行工具、正文、推理等其它 parts 原样保留。
 */
fun List<UIMessage>.withToolBatchStates(updatedTools: List<UIMessagePart.Tool>): List<UIMessage> {
    if (isEmpty()) return this
    val lastMessage = last()
    var index = 0
    val updatedParts = lastMessage.parts.map { part ->
        if (part is UIMessagePart.Tool && !part.isExecuted) {
            updatedTools.getOrNull(index++) ?: part
        } else {
            part
        }
    }
    if (updatedParts == lastMessage.parts) return this
    return dropLast(1) + lastMessage.copy(parts = updatedParts)
}

/**
 * 把一批已处理工具的结果写回最后一条消息：按 `toolCallId` 原地替换 Tool part（保持文本与 parts 顺序）。
 * 只替换存在结果的未执行工具；已有结果（`isExecuted == true`）的工具不会被覆盖/重跑。
 */
fun List<UIMessage>.withToolBatchResults(results: List<UIMessagePart.Tool>): List<UIMessage> {
    if (isEmpty()) return this
    val lastMessage = last()
    val byId = results.associateBy { it.toolCallId }
    val updatedParts = lastMessage.parts.map { part ->
        if (part is UIMessagePart.Tool && !part.isExecuted) {
            byId[part.toolCallId] ?: part
        } else {
            part
        }
    }
    if (updatedParts == lastMessage.parts) return this
    return dropLast(1) + lastMessage.copy(parts = updatedParts)
}

/**
 * 执行阶段分类：把已决定的整批工具分成
 * - [immediateResults]：无需真正执行即可写回结果的工具（Denied 生成统一 error、Answered 使用答案）；
 * - [executableTools]：需要真正调用工具的执行列表（Auto / Approved），保持原始顺序；
 * - [pendingTools]：仍为 Pending 的工具（正常已被 [decideToolBatch] 拦截，仅作防御）。
 *
 * 三者都按 `toolCallId` 去重，确保每个 callId 至多执行/写回一次。
 */
data class ToolBatchExecutionPlan(
    val immediateResults: List<UIMessagePart.Tool>,
    val executableTools: List<UIMessagePart.Tool>,
    val pendingTools: List<UIMessagePart.Tool>,
)

fun planToolBatchExecution(
    tools: List<UIMessagePart.Tool>,
    json: Json,
): ToolBatchExecutionPlan {
    val immediate = arrayListOf<UIMessagePart.Tool>()
    val executable = arrayListOf<UIMessagePart.Tool>()
    val pending = arrayListOf<UIMessagePart.Tool>()
    val seenCallIds = HashSet<String>()
    tools.forEach { tool ->
        if (!seenCallIds.add(tool.toolCallId)) return@forEach
        when (val state = tool.approvalState) {
            is ToolApprovalState.Denied -> {
                val reason = state.reason
                immediate += tool.copy(
                    output = listOf(
                        UIMessagePart.Text(
                            json.encodeToString(
                                buildJsonObject {
                                    put(
                                        "error",
                                        JsonPrimitive(
                                            "Tool execution denied by user. Reason: " +
                                                (reason.ifBlank { "No reason provided" })
                                        )
                                    )
                                }
                            )
                        )
                    )
                )
            }

            is ToolApprovalState.Answered -> {
                immediate += tool.copy(output = listOf(UIMessagePart.Text(state.answer)))
            }

            is ToolApprovalState.Pending -> {
                pending += tool
            }

            else -> executable += tool
        }
    }
    return ToolBatchExecutionPlan(
        immediateResults = immediate,
        executableTools = executable,
        pendingTools = pending,
    )
}
