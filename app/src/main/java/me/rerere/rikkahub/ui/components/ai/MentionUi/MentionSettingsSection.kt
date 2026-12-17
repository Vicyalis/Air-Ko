package me.rerere.rikkahub.ui.components.ai.mentionui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Palette
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.switchItem
import java.util.Locale

/**
 * 设置 → 偏好设置 → 界面偏好 底部的“提及与调用样式”卡片：
 * DSH / Codex 预设、启用开关、实时预览、`/` 与 `@` 字体颜色（色板 + hex 输入）。
 */
@Composable
fun MentionAppearanceSettingsSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val visuals = rememberMentionVisuals()
    val prefsState by MentionUiPrefs.state.collectAsState()

    CardGroup(
        modifier = modifier.testTag("mention_settings_section"),
        title = { Text("提及与调用样式") },
    ) {
        formItem(
            headlineContent = { Text("风格预设") },
            supportingContent = { Text("DSH / Codex 一键换色；改动任一颜色会自动切到自定义") },
            leadingContent = { CardGroupIcon(HugeIcons.Palette) },
        ) {
            ConnectedChoiceButtons(
                options = MentionUiPreset.entries,
                selected = prefsState.preset,
                onSelect = { preset ->
                    MentionUiPrefs.setPreset(
                        context = context,
                        preset = preset,
                        // 第一次切到“自定义”时用当前生效色作为起点，避免 DSH/Codex → 自定义 跳色
                        seedFrom = visuals.takeIf {
                            preset == MentionUiPreset.CUSTOM && prefsState.preset != MentionUiPreset.CUSTOM
                        },
                    )
                },
                minHeight = 52.dp,
            ) { preset, selected ->
                Text(
                    text = preset.label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }

        switchItem(
            checked = prefsState.enabled,
            onCheckedChange = { MentionUiPrefs.setEnabled(context, it) },
            supportingContent = { Text("输入框内 / 与 @ 调用换色，并在下方浮出胶囊") },
            headlineContent = { Text("启用彩色高亮") },
        )

        formItem(headlineContent = { Text("预览") }) {
            MentionCapsulePreview(visuals = visuals)
        }

        formItem(
            headlineContent = {
                MentionColorHeadline(
                    badge = "/",
                    label = "/ 调用字体颜色",
                    accent = visuals.slash,
                    hex = visuals.slash.toMentionHex(),
                )
            },
            supportingContent = { Text("技能、MCP、插件") },
        ) {
            MentionColorEditor(
                accent = visuals.slash,
                value = visuals.slash.toMentionHex(),
                onColorSelected = { hex ->
                    MentionUiPrefs.setCustomColor(context, MentionKind.Slash, hex, seedFrom = visuals)
                },
            )
        }

        formItem(
            headlineContent = {
                MentionColorHeadline(
                    badge = "@",
                    label = "@ 提及字体颜色",
                    accent = visuals.at,
                    hex = visuals.at.toMentionHex(),
                )
            },
            supportingContent = { Text("模式注入、Lorebook、工作区文件") },
        ) {
            MentionColorEditor(
                accent = visuals.at,
                value = visuals.at.toMentionHex(),
                onColorSelected = { hex ->
                    MentionUiPrefs.setCustomColor(context, MentionKind.Mention, hex, seedFrom = visuals)
                },
            )
        }
    }
}

@Composable
private fun MentionColorHeadline(
    badge: String,
    label: String,
    accent: Color,
    hex: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .background(accent.copy(alpha = 0.16f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = badge,
                color = accent,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = hex,
            color = accent,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun MentionColorEditor(
    accent: Color,
    value: String,
    onColorSelected: (String) -> Unit,
) {
    var hexInput by remember { mutableStateOf(value) }
    var hexValid by remember { mutableStateOf(true) }

    LaunchedEffect(value) {
        // 预设切换 / 色板点击后同步输入框；用户输入到一半的非法中间态不改 value，也不会被覆盖。
        if (normalizeMentionHexColor(hexInput) != value) {
            hexInput = value
            hexValid = true
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MentionPaletteSwatches.forEach { swatch ->
                val swatchHex = swatch.toMentionHex()
                val selected = normalizeMentionHexColor(hexInput) == swatchHex
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(swatch)
                        .then(
                            if (selected) {
                                Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                            } else {
                                Modifier.border(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    CircleShape,
                                )
                            }
                        )
                        .clickable(role = Role.Button) {
                            hexInput = swatchHex
                            hexValid = true
                            onColorSelected(swatchHex)
                        }
                        .testTag("mention_color_swatch_$swatchHex"),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Icon(
                            imageVector = HugeIcons.Tick02,
                            contentDescription = "已选颜色",
                            tint = if (swatch.luminance() > 0.55f) Color(0xFF10161F) else Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = hexInput,
                onValueChange = { input ->
                    val limited = input.take(9).uppercase(Locale.ROOT)
                    hexInput = limited
                    val normalized = normalizeMentionHexColor(limited)
                    hexValid = normalized != null
                    if (normalized != null) onColorSelected(normalized)
                },
                modifier = Modifier.weight(1f),
                label = { Text("Hex") },
                placeholder = { Text("#RRGGBB") },
                singleLine = true,
                isError = !hexValid,
                shape = MaterialTheme.shapes.large,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    imeAction = ImeAction.Done,
                ),
            )
            Surface(
                modifier = Modifier.size(56.dp),
                shape = MaterialTheme.shapes.large,
                color = accent.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
            ) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Aa",
                        color = accent,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        Text(
            text = if (hexValid) {
                "点色板或输入 #RRGGBB 立即生效；修改颜色会切到自定义"
            } else {
                "颜色格式应为 #RRGGBB（例如 #22D3EE）"
            },
            style = MaterialTheme.typography.labelSmall,
            color = if (hexValid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
    }
}

/** 自定义颜色色板：选对浅色 / 深色主题都尽量清晰的中性偏亮色，具体颜色可直接用 Hex 输入。 */
private val MentionPaletteSwatches: List<Color> = listOf(
    Color(0xFF0E7490), // teal
    Color(0xFF2563EB), // blue
    Color(0xFF4F46E5), // indigo
    Color(0xFF7C3AED), // violet
    Color(0xFFC026D3), // fuchsia
    Color(0xFFDB2777), // pink
    Color(0xFFE11D48), // rose
    Color(0xFFEA580C), // orange
    Color(0xFFCA8A04), // amber
    Color(0xFF059669), // emerald
    Color(0xFF0D9488), // teal 600
    Color(0xFF64748B), // slate
)
