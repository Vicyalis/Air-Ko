package me.rerere.rikkahub.ui.components.ai.mentionui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AtSign
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CommandLine
import me.rerere.hugeicons.stroke.File02

val MentionKind.icon: ImageVector
    get() = when (this) {
        MentionKind.Slash -> HugeIcons.CommandLine
        MentionKind.Mention -> HugeIcons.AtSign
        MentionKind.Workspace -> HugeIcons.File02
    }

/**
 * 输入框下方的长圆角胶囊：把当前文本里的 `/` 调用与 `@` 提及包在一条可横向滚动的胶囊里。
 * 底色 / 描边由预设决定（DSH tinted、Codex 中性边框、自定义按两类颜色混合），chip 文本用各自的调用色。
 */
@Composable
fun MentionCapsule(
    visuals: MentionVisuals,
    tokens: List<MentionToken>,
    onRemove: ((MentionToken) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (tokens.isEmpty()) return
    val scrollState = rememberScrollState()
    LaunchedEffect(tokens.size) {
        // 新选中的调用通常在末尾：等布局给出最新 maxValue 后滚到最右，让新 chip 可见；放得下时是 no-op。
        withFrameNanos { }
        if (scrollState.maxValue > 0) scrollState.animateScrollTo(scrollState.maxValue)
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("mention_capsule"),
        shape = RoundedCornerShape(999.dp),
        color = visuals.capsuleContainer,
        border = BorderStroke(1.dp, visuals.capsuleBorder),
        tonalElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tokens.forEach { token ->
                key(token.start, token.end, token.kind) {
                    MentionChip(
                        token = token,
                        visuals = visuals,
                        onClick = onRemove?.let { remove -> { remove(token) } },
                    )
                }
            }
        }
    }
}

/**
 * 单个调用 chip：圆角描边 + 轻背景 + 与普通文字不同的调用色。
 * 可点击时（聊天输入框里）整颗 chip 即移除按钮，右侧带 × 作为可点击提示。
 */
@Composable
fun MentionChip(
    token: MentionToken,
    visuals: MentionVisuals,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val accent = visuals.colorFor(token.kind)
    val content: @Composable () -> Unit = {
        Row(
            modifier = Modifier.padding(
                start = 10.dp,
                end = if (onClick != null) 7.dp else 11.dp,
                top = 4.dp,
                bottom = 4.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = token.kind.icon,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = accent,
            )
            Text(
                text = token.display,
                modifier = Modifier.widthIn(max = 220.dp),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (onClick != null) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = "移除 ${token.display}",
                    modifier = Modifier.size(13.dp),
                    tint = accent.copy(alpha = 0.72f),
                )
            }
        }
    }
    val shape = RoundedCornerShape(999.dp)
    val fill = visuals.chipFill(accent)
    val stroke = BorderStroke(1.dp, visuals.chipBorder(accent))
    // 不用 Surface(onClick)：那会强制 48dp 最小触控高度，把胶囊撑得过厚；改为自绘 clickable（仍保留按钮语义）。
    val interactionModifier = if (onClick != null) {
        Modifier
            .clip(shape)
            .clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Surface(
        modifier = modifier.testTag("mention_chip").then(interactionModifier),
        shape = shape,
        color = fill,
        contentColor = accent,
        border = stroke,
        tonalElevation = 0.dp,
        content = content,
    )
}

private const val MENTION_PREVIEW_TEXT = "请 /code-review 结合 @项目设定 检查这次改动"

/** 设置页的实时预览：输入框内 token 变色 + 下方胶囊 chip 的最终效果。 */
@Composable
fun MentionCapsulePreview(
    visuals: MentionVisuals,
    modifier: Modifier = Modifier,
) {
    val tokens = remember { parseMentionTokens(MENTION_PREVIEW_TEXT) }
    val annotated = remember(tokens, visuals.slash, visuals.at) {
        buildAnnotatedString {
            var cursor = 0
            tokens.forEach { token ->
                append(MENTION_PREVIEW_TEXT.substring(cursor, token.start))
                withStyle(
                    SpanStyle(
                        color = visuals.colorFor(token.kind),
                        fontWeight = FontWeight.SemiBold,
                    )
                ) {
                    append(MENTION_PREVIEW_TEXT.substring(token.start, token.end))
                }
                cursor = token.end
            }
            append(MENTION_PREVIEW_TEXT.substring(cursor))
        }
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("mention_preview"),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = annotated,
                style = MaterialTheme.typography.bodyMedium,
            )
            MentionCapsule(
                visuals = visuals,
                tokens = tokens,
                onRemove = null,
            )
        }
    }
}
