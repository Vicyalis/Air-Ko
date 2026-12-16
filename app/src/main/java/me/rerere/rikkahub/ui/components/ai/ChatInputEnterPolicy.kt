package me.rerere.rikkahub.ui.components.ai

import androidx.compose.ui.text.TextRange

/**
 * 一次 Enter / 发送键的语义动作（W1 7/8 的统一入口）。
 *
 * 硬件键盘的 `onPreviewKeyEvent` 与 IME 的 `onKeyboardAction` 都只调用
 * [decideChatInputEnter] 得到唯一动作，再走同一个执行函数，避免两条路径各自发送。
 */
sealed interface ChatInputEnterAction {
    /** 候选可见：选中高亮候选并填入输入框，但不发送（sendOnEnter=false 的 Enter、鼠标点选）。 */
    data class SelectOnly(val index: Int) : ChatInputEnterAction

    /** 候选可见且 sendOnEnter=true：选中高亮候选 → 等待 onSelected 副作用落地 → 发送。 */
    data class SelectAndSend(val index: Int) : ChatInputEnterAction

    /** 无候选且 sendOnEnter=true：发送当前内容。 */
    data object Send : ChatInputEnterAction

    /** 不发送，交给 TextField / IME 默认处理（换行）；sendOnEnter=false 且无候选，或 Shift+Enter。 */
    data object Newline : ChatInputEnterAction

    /** 什么也不做（IME 正在组合文本、候选发送进行中）；硬件事件不消费、交还 IME/TextField。 */
    data object None : ChatInputEnterAction
}

/**
 * Enter 语义的纯 reducer（可单测）。
 *
 * 规则（与 `takeover/designs/2026-12-16-w1-trust-fixes.md` §5 一致）：
 * 1. `isSending`（候选选中→副作用→发送的异步链进行中）时忽略重复 Enter；
 * 2. IME composing 中（`compositionActive`）不发送、不选候选，交给 IME 提交组合文本；
 * 3. `shiftPressed`（Shift+Enter）永远是换行，不发送、不选候选；
 * 4. 候选列表可见（`completionSize > 0`，包括文本仅为 `/` 或 `@` 的裸触发）：
 *    选中当前高亮项（索引越界/列表刷新后回退到有效范围），`sendOnEnter` 决定选后是否直接发送；
 *    裸 `/` / `@` 不再被当作普通消息发出；
 * 5. 无候选：`sendOnEnter=true` 且输入非空（文本或附件）→ 发送；否则换行（交 TextField 默认处理）。
 *
 * @param selection 当前选区快照；候选 provider 已按 text+selection 计算列表，Enter 语义不因选区改变
 * @param completionSize 当前可见候选数量（0 表示无候选）
 * @param selectedIndex 当前高亮索引（越界时夹到有效范围）
 * @param isEmpty 输入是否为空（文本空白且没有附件/图片等）
 */
fun decideChatInputEnter(
    text: String,
    selection: TextRange,
    compositionActive: Boolean,
    completionSize: Int,
    selectedIndex: Int,
    sendOnEnter: Boolean,
    isEmpty: Boolean = text.isBlank(),
    isSending: Boolean = false,
    shiftPressed: Boolean = false,
): ChatInputEnterAction {
    if (isSending) return ChatInputEnterAction.None
    if (compositionActive) return ChatInputEnterAction.None
    if (shiftPressed) return ChatInputEnterAction.Newline
    if (completionSize > 0) {
        val index = selectedIndex.coerceIn(0, completionSize - 1)
        return if (sendOnEnter) {
            ChatInputEnterAction.SelectAndSend(index)
        } else {
            ChatInputEnterAction.SelectOnly(index)
        }
    }
    if (!sendOnEnter) return ChatInputEnterAction.Newline
    if (isEmpty) return ChatInputEnterAction.Newline
    return ChatInputEnterAction.Send
}
