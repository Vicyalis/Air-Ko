package me.rerere.rikkahub.ui.pages.setting.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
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

/**
 * 带 Auto 开关的数值步进器：`[Auto]` 选中时只显示 [autoSummary]（Auto 的实际语义）；
 * 取消 Auto 后显示 `− 当前值 +`，点数值可弹出数字输入框直接键入任意值（不再被滑块范围硬卡）。
 *
 * 同一个控件服务 Harness 的步数、上下文预算、工具输出、重试和子智能体深度/并发。
 * [value] 在 [auto] 为 true 时传“关闭 Auto 后使用的兜底数字”，父级按自己的语义决定该值。
 */
@Composable
internal fun AutoNumberStepper(
    label: String,
    auto: Boolean,
    value: Int,
    valueRange: IntRange,
    autoSummary: String,
    valueText: (Int) -> String,
    onValueChange: (Int) -> Unit,
    onAutoChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var editing by remember { mutableStateOf(false) }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = auto,
            onClick = { onAutoChange(!auto) },
            label = { Text("Auto") },
        )
        if (auto) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Text(
                    text = autoSummary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        } else {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onValueChange((value - 1).coerceAtLeast(valueRange.first)) },
                        enabled = value > valueRange.first,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.MinusSign,
                            contentDescription = "减少$label",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    TextButton(
                        onClick = { editing = true },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text(
                            text = valueText(value),
                            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                        )
                    }
                    IconButton(
                        onClick = { onValueChange((value + 1).coerceAtMost(valueRange.last)) },
                        enabled = value < valueRange.last,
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
    if (editing) {
        NumberInputDialog(
            title = label,
            initial = value,
            range = valueRange,
            valueText = valueText,
            onDismiss = { editing = false },
            onConfirm = { newValue ->
                editing = false
                onValueChange(newValue)
            },
        )
    }
}

/** 数字输入对话框：直接键入数值，仅允许 [range] 内整数；步进器点数字即可打开。 */
@Composable
private fun NumberInputDialog(
    title: String,
    initial: Int,
    range: IntRange,
    valueText: (Int) -> String,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    var input by remember { mutableStateOf(initial.toString()) }
    val parsed = input.toIntOrNull()
    val valid = parsed != null && parsed in range
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { raw -> input = raw.filter { it.isDigit() }.take(9) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                isError = input.isNotEmpty() && !valid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = {
                    Text(
                        text = if (input.isNotEmpty() && !valid) {
                            "请输入 ${valueText(range.first)} – ${valueText(range.last)} 之间的整数"
                        } else {
                            "范围 ${valueText(range.first)} – ${valueText(range.last)}"
                        }
                    )
                },
            )
        },
        confirmButton = {
            TextButton(
                onClick = { parsed?.let(onConfirm) },
                enabled = valid,
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
