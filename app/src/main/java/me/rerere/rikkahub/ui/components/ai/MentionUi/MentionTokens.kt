package me.rerere.rikkahub.ui.components.ai.mentionui

/**
 * `/` 调用与 `@` 提及的 token 解析。
 *
 * 纯函数，只服务输入框展示（输入内变色 + 下方胶囊），不修改输入文本，也不参与 Enter / 发送判断。
 * 解析规则与现有 completion providers 对齐：
 * - `/`：技能 / MCP / 插件；`@`：模式注入 / Lorebook；
 * - 工作区文件由 `@` 候选选中，但 insertText 是不带 `@` 的 `/workspace/...` 路径
 *   （见 WorkspaceCompletionProvider），这里统一归为 [MentionKind.Workspace]；
 * - 触发符必须位于文本开头或空白 / 括号 / 引号 / 标点之后（`https://`、`and/or` 不算）；
 * - token 到空白或句读为止，裸 `/`、`@` 不算调用，其它含内部 `/` 的 `/...`（如 `/usr/bin/env`）视为路径；
 * - 从候选列表选中的 token 通过 [PinnedMention] 精确匹配，因此名称 / 路径内含空格也能完整识别。
 */

enum class MentionKind {
    /** `/技能名`、`/MCP`、`/插件`。 */
    Slash,

    /** `@模式注入`、`@Lorebook`。 */
    Mention,

    /** 工作区文件：文本里是 `/workspace/...` 路径，但由 `@` 候选选中，展示时按 @ 提及配色。 */
    Workspace,
}

/** 从候选列表选中后插入 input 的 token 记录（保留完整名称，含空格的多词名称 / 路径也能被识别）。 */
data class PinnedMention(
    val kind: MentionKind,
    val text: String,
)

data class MentionToken(
    val kind: MentionKind,
    val start: Int,
    val end: Int,
    val raw: String,
) {
    /** 胶囊里展示的文字：工作区文件在输入文本中是不带 @ 的路径，胶囊里补回 @ 提及语义。 */
    val display: String
        get() = if (kind == MentionKind.Workspace) "@$raw" else raw
}

/** 选中工作区文件后文本里出现的是 `/workspace/...` 路径（而非 `@` 前缀）。 */
fun isWorkspaceMentionRaw(raw: String): Boolean =
    raw == "/workspace" || raw.startsWith("/workspace/")

/**
 * 解析当前文本里的调用 token。
 *
 * @param pinned 用户从候选列表选中过的 token（按选中顺序）；只有仍在文本里以独立 token 形式存在时才生效。
 */
fun parseMentionTokens(
    text: String,
    pinned: List<PinnedMention> = emptyList(),
): List<MentionToken> {
    if (text.isEmpty()) return emptyList()
    val claimed = BooleanArray(text.length)
    val tokens = ArrayList<MentionToken>()

    // 1) 先认选中过的完整 token：可以包含空格（多词技能名 / 注入名 / 工作区路径）。
    pinned.forEach { mention ->
        val raw = mention.text
        if (raw.length < 2) return@forEach
        if (raw[0] != '/' && raw[0] != '@') return@forEach
        var searchFrom = 0
        while (searchFrom <= text.length - raw.length) {
            val start = text.indexOf(raw, searchFrom)
            if (start < 0) break
            val end = start + raw.length
            if (isMentionStartBoundary(text, start) &&
                isMentionEndBoundary(text, end) &&
                !rangeClaimed(claimed, start, end)
            ) {
                markClaimed(claimed, start, end)
                tokens += MentionToken(mention.kind, start, end, raw)
                break
            }
            searchFrom = start + 1
        }
    }

    // 2) 文本启发式：没选中过、直接手打或粘贴进来的 `/...` / `@...` 也能识别。
    var index = 0
    while (index < text.length) {
        val trigger = text[index]
        if ((trigger == '/' || trigger == '@') && !claimed[index] && isMentionStartBoundary(text, index)) {
            var end = index + 1
            while (end < text.length && !text[end].isMentionStop() && !claimed[end]) end++
            while (end > index + 1 && text[end - 1] == '.') end--
            if (end > index + 1) {
                val raw = text.substring(index, end)
                val kind = when {
                    trigger == '@' -> MentionKind.Mention
                    isWorkspaceMentionRaw(raw) -> MentionKind.Workspace
                    // 其它带内部 `/` 的（如 /usr/bin/env）更像路径而不是 / 调用
                    raw.indexOf('/', 1) >= 0 -> null
                    else -> MentionKind.Slash
                }
                if (kind != null && !rangeClaimed(claimed, index, end)) {
                    markClaimed(claimed, index, end)
                    tokens += MentionToken(kind, index, end, raw)
                    index = end
                    continue
                }
            }
        }
        index++
    }

    return tokens.sortedBy { it.start }
}

/** 根据候选的 insertText 推断选中后应记录的调用类型；不像调用（没有 `/` / `@` 前缀）时返回 null。 */
fun mentionKindForInserted(insertedText: String): MentionKind? {
    val raw = insertedText.trimEnd()
    if (raw.length < 2) return null
    return when {
        raw.startsWith("@") -> MentionKind.Mention
        isWorkspaceMentionRaw(raw) -> MentionKind.Workspace
        raw.startsWith("/") && raw.indexOf('/', 1) < 0 -> MentionKind.Slash
        else -> null
    }
}

/**
 * 点击胶囊移除调用时要删除的文本范围（[start, end)）：token 本身 + 紧跟的一个普通空格，
 * 避免留下两个连续空格。返回 null 表示 token 已与文本不一致（例如过期的点击）。
 */
fun mentionRemovalRange(text: String, token: MentionToken): IntRange? {
    if (token.start < 0 || token.end > text.length || token.start >= token.end) return null
    if (text.substring(token.start, token.end) != token.raw) return null
    var end = token.end
    if (end < text.length && text[end] == ' ') end++
    return token.start until end
}

private const val MENTION_OPEN_BOUNDARIES = "([{<\"'“”‘’（【《「『，。、；：！？,;:!?"

// 遇到这些字符即认为 token 结束（句读 / 括号 / 引号）；`.` 不算（文件名、路径里常见），只在末尾裁剪。
private const val MENTION_STOPS = ",;:!?)]}）】》」』”’\"'，。、；：！？"

private fun isMentionStartBoundary(text: String, index: Int): Boolean {
    if (index == 0) return true
    val previous = text[index - 1]
    return previous.isWhitespace() || previous in MENTION_OPEN_BOUNDARIES
}

private fun isMentionEndBoundary(text: String, end: Int): Boolean {
    if (end >= text.length) return true
    val next = text[end]
    return next.isWhitespace() || next == '.' || next in MENTION_OPEN_BOUNDARIES || next in MENTION_STOPS
}

private fun Char.isMentionStop(): Boolean = isWhitespace() || this in MENTION_STOPS

private fun rangeClaimed(claimed: BooleanArray, start: Int, end: Int): Boolean {
    for (i in start until end) if (claimed[i]) return true
    return false
}

private fun markClaimed(claimed: BooleanArray, start: Int, end: Int) {
    for (i in start until end) claimed[i] = true
}
