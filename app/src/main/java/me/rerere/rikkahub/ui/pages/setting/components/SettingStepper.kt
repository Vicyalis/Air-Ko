package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.MinusSign
import me.rerere.hugeicons.stroke.PlusSign

/**
 * 设置页通用数字步进器：− / 当前值 / +。
 *
 * 用于主动助手的间隔、冷却、上限、静默时段，以及子智能体的深度与并发。这些值都是小整数，
 * 用步进器比滑块更好精确落值；[label] 同时用于上方标题和无障碍描述。
 */
@Composable
internal fun NumberStepper(
    label: String,
    value: Int,
    range: IntRange,
    modifier: Modifier = Modifier,
    onChange: (Int) -> Unit,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { if (value > range.first) onChange(value - 1) },
                    enabled = value > range.first,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.MinusSign,
                        contentDescription = "减少$label",
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = value.toString(),
                    modifier = Modifier.widthIn(min = 28.dp),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                )
                IconButton(
                    onClick = { if (value < range.last) onChange(value + 1) },
                    enabled = value < range.last,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.PlusSign,
                        contentDescription = "增加$label",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
