/*
 * 全局工具审批策略（设置 → 权限与审查）。
 *
 * 独立 SharedPreferences，不进 DataStore 的 Settings：这是「这台设备上的安全偏好」，
 * 不应被配置导入导出带去别的设备；也避免与 Settings.kt 的并行改动冲突。
 *
 * 三种模式：
 *  - REVIEW_ALL  全部审查：所有工具调用执行前都询问（ask_user 的审批就是提问流程，保持原样）
 *  - FOLLOW_TOOL 跟随单项：默认，保留各助手 / 设备控制 / 工作区 / MCP / 单项开关的既有语义
 *  - ALLOW_ALL   全部放行：所有工具直接执行，不再询问（ask_user 仍为提问交互）
 *
 * 接入点：ChatToolFactory.createTools() 返回工具列表前调用
 *   GlobalApprovalPolicy.apply(tools, context)
 * 覆盖发生在最终工具列表上，因此设备工具、虚拟屏工具、LocalTools、MCP、技能 / 插件创作工具
 * 都会统一生效。子智能体复用同一份工具列表：全部审查下 needsApproval 的工具会被
 * GenerationLoop 自动 Denied（不能绕过）；全部放行下也随之为 false。
 */
package me.rerere.rikkahub.data.security

import android.content.Context
import kotlinx.serialization.json.JsonElement
import me.rerere.ai.core.Tool

/** 全局工具审批策略。`label` / `description` 直接给设置页展示。 */
enum class GlobalApprovalMode(val label: String, val description: String) {
    REVIEW_ALL(
        label = "全部审查",
        description = "所有工具调用都先询问你（提问工具除外）。",
    ),
    FOLLOW_TOOL(
        label = "跟随单项",
        description = "按助手、设备控制、工作区与工具的单独设置决定。",
    ),
    ALLOW_ALL(
        label = "全部放行",
        description = "所有工具直接执行，不再询问（提问工具除外）。",
    );

    companion object {
        val DEFAULT: GlobalApprovalMode = FOLLOW_TOOL

        /** 容错解析：未知 / 空值回退到默认，避免旧数据或手改 prefs 把策略卡死。 */
        fun fromStored(raw: String?): GlobalApprovalMode =
            entries.firstOrNull { it.name == raw } ?: DEFAULT
    }
}

object GlobalApprovalPolicy {
    const val PREFS_NAME = "global_approval_policy"
    const val KEY_MODE = "mode"

    /**
     * 提问不是权限动作：它的「审批」就是提问 UI。两种全量模式都不改它，
     * 否则「全部放行」会绕过 HITL 直接执行 ask_user 并抛错。
     */
    const val ASK_USER_TOOL_NAME = "ask_user"

    fun mode(context: Context): GlobalApprovalMode = GlobalApprovalMode.fromStored(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_MODE, null)
    )

    fun setMode(context: Context, mode: GlobalApprovalMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.name)
            .apply()
    }

    /** 读取当前设备模式并覆盖工具列表；ChatToolFactory 接入时使用这个重载。 */
    fun apply(tools: List<Tool>, context: Context): List<Tool> = apply(tools, mode(context))

    /**
     * 纯函数重载（单测或调用方已持有 mode 时使用）。
     * 不修改入参列表和原 Tool；返回新列表。
     */
    fun apply(tools: List<Tool>, mode: GlobalApprovalMode): List<Tool> {
        val override: (JsonElement) -> Boolean = when (mode) {
            GlobalApprovalMode.REVIEW_ALL -> { _ -> true }
            GlobalApprovalMode.ALLOW_ALL -> { _ -> false }
            GlobalApprovalMode.FOLLOW_TOOL -> return tools
        }
        return tools.map { tool ->
            if (tool.name == ASK_USER_TOOL_NAME) tool else tool.copy(needsApproval = override)
        }
    }
}
