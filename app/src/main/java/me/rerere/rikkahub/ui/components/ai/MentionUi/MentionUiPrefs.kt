package me.rerere.rikkahub.ui.components.ai.mentionui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import java.util.Locale

/**
 * 提及与调用（`/`、`@`）外观设置：DSH / Codex 预设 + 可自定义的两类字体颜色。
 *
 * 存在独立的 SharedPreferences（[PREFS_NAME]）而不是 DataStore 的 Settings，避免与全局设置结构耦合；
 * 通过 [state] 这个 StateFlow 即时广播给聊天输入框（无需重启页面）。
 * 颜色预设区分浅色 / 深色主题（[MentionUiPalette.resolve]），自定义颜色按用户输入的原样使用。
 */
enum class MentionUiPreset(val label: String) {
    DSH("DSH"),
    CODEX("Codex"),
    CUSTOM("自定义"),
}

@Immutable
data class MentionUiState(
    val preset: MentionUiPreset = MentionUiPreset.DSH,
    val enabled: Boolean = true,
    val customSlashHex: String = MentionUiPalette.defaultCustomSlashHex,
    val customAtHex: String = MentionUiPalette.defaultCustomAtHex,
)

/** 当前主题下解析完成、可直接用于绘制的一组颜色。 */
@Immutable
data class MentionVisuals(
    val enabled: Boolean,
    val preset: MentionUiPreset,
    val dark: Boolean,
    val slash: Color,
    val at: Color,
    val capsuleBorder: Color,
    val capsuleContainer: Color,
    val capsuleTinted: Boolean,
) {
    fun colorFor(kind: MentionKind): Color = when (kind) {
        MentionKind.Slash -> slash
        MentionKind.Mention, MentionKind.Workspace -> at
    }

    fun accentForTrigger(trigger: Char?): Color = if (trigger == '@') at else slash

    /** 胶囊内 chip 的轻背景。 */
    fun chipFill(accent: Color): Color = accent.copy(alpha = if (dark) 0.20f else 0.11f)

    /** 胶囊内 chip 的描边。 */
    fun chipBorder(accent: Color): Color = accent.copy(alpha = if (dark) 0.55f else 0.40f)

    /** 候选列表高亮行 / 选中行的轻背景。 */
    fun selectedFill(accent: Color): Color = accent.copy(alpha = if (dark) 0.22f else 0.13f)

    /** 候选列表图标徽章的背景。 */
    fun iconBadgeFill(accent: Color): Color = accent.copy(alpha = if (dark) 0.20f else 0.11f)

    /** 实心 accent 上的文字颜色（候选行尾的 ↵ 提示）。 */
    fun contentColorOn(accent: Color): Color =
        if (accent.luminance() > 0.52f) Color(0xFF10161F) else Color.White
}

/** 纯色板解析结果（不含依赖 Material 主题的胶囊底色），便于单测。 */
@Immutable
data class MentionPaletteColors(
    val slash: Color,
    val at: Color,
    val capsuleAccent: Color,
    val tintedCapsule: Boolean,
)

object MentionUiPalette {
    const val defaultCustomSlashHex: String = "#0E7490"
    const val defaultCustomAtHex: String = "#3B5BDB"

    // DSH：DeepSeek 蓝 + 青色，胶囊用带蓝调的 tinted 玻璃感底色。
    private val DshSlashLight = Color(0xFF0E7490)
    private val DshSlashDark = Color(0xFF67E8F9)
    private val DshAtLight = Color(0xFF3B5BDB)
    private val DshAtDark = Color(0xFF8AB4FF)
    private val DshCapsuleLight = Color(0xFF2563EB)
    private val DshCapsuleDark = Color(0xFF7AA2FF)

    // Codex：琥珀 + 翠绿，胶囊是中性灰描边 / 中性底色（终端感）。
    private val CodexSlashLight = Color(0xFFB45309)
    private val CodexSlashDark = Color(0xFFFBBF24)
    private val CodexAtLight = Color(0xFF047857)
    private val CodexAtDark = Color(0xFF34D399)
    private val CodexCapsuleLight = Color(0xFF64748B)
    private val CodexCapsuleDark = Color(0xFF94A3B8)

    fun resolve(state: MentionUiState, dark: Boolean): MentionPaletteColors = when (state.preset) {
        MentionUiPreset.DSH -> MentionPaletteColors(
            slash = if (dark) DshSlashDark else DshSlashLight,
            at = if (dark) DshAtDark else DshAtLight,
            capsuleAccent = if (dark) DshCapsuleDark else DshCapsuleLight,
            tintedCapsule = true,
        )

        MentionUiPreset.CODEX -> MentionPaletteColors(
            slash = if (dark) CodexSlashDark else CodexSlashLight,
            at = if (dark) CodexAtDark else CodexAtLight,
            capsuleAccent = if (dark) CodexCapsuleDark else CodexCapsuleLight,
            tintedCapsule = false,
        )

        MentionUiPreset.CUSTOM -> {
            val slash = parseMentionHexColor(state.customSlashHex)
                ?: if (dark) DshSlashDark else DshSlashLight
            val at = parseMentionHexColor(state.customAtHex)
                ?: if (dark) DshAtDark else DshAtLight
            MentionPaletteColors(
                slash = slash,
                at = at,
                capsuleAccent = lerp(slash, at, 0.5f),
                tintedCapsule = true,
            )
        }
    }
}

/** 把偏好状态解析成当前主题下实际使用的颜色（胶囊底色 / 描边跟随 Material 主题）。 */
fun MentionUiState.resolveVisuals(dark: Boolean, colorScheme: ColorScheme): MentionVisuals {
    val palette = MentionUiPalette.resolve(this, dark)
    val capsuleAccent = palette.capsuleAccent
    val capsuleContainer = if (palette.tintedCapsule) {
        lerp(colorScheme.surfaceContainerHigh, capsuleAccent, if (dark) 0.14f else 0.08f)
    } else {
        colorScheme.surfaceContainerHighest
    }
    val capsuleBorder = if (palette.tintedCapsule) {
        capsuleAccent.copy(alpha = if (dark) 0.62f else 0.46f)
    } else {
        capsuleAccent.copy(alpha = if (dark) 0.55f else 0.50f)
    }
    return MentionVisuals(
        enabled = enabled,
        preset = preset,
        dark = dark,
        slash = palette.slash,
        at = palette.at,
        capsuleBorder = capsuleBorder,
        capsuleContainer = capsuleContainer,
        capsuleTinted = palette.tintedCapsule,
    )
}

object MentionUiPrefs {
    const val PREFS_NAME: String = "mention_ui_prefs"
    const val KEY_PRESET: String = "preset"
    const val KEY_HIGHLIGHT_ENABLED: String = "highlight_enabled"
    const val KEY_CUSTOM_SLASH_COLOR: String = "custom_slash_color"
    const val KEY_CUSTOM_AT_COLOR: String = "custom_at_color"
    const val KEY_CUSTOM_SEEDED: String = "custom_seeded"

    @Volatile
    private var appContext: Context? = null

    private val _state = MutableStateFlow(MentionUiState())

    /** 当前偏好；[init] 之后从 SharedPreferences 载入，之后所有修改即时反映到这里。 */
    val state: StateFlow<MentionUiState> = _state.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        _state.value = read(app)
    }

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        init(context)
        val app = context.applicationContext
        prefs(app).edit().putBoolean(KEY_HIGHLIGHT_ENABLED, enabled).apply()
        _state.value = _state.value.copy(enabled = enabled)
    }

    /**
     * 切换预设。切到 [MentionUiPreset.CUSTOM] 且尚未自定义过时，用 [seedFrom]（当前生效色）作为自定义初值，
     * 这样 DSH / Codex → 自定义 不会跳色；已经改过自定义色则保留用户自己的值。
     */
    @Synchronized
    fun setPreset(
        context: Context,
        preset: MentionUiPreset,
        seedFrom: MentionVisuals? = null,
    ) {
        init(context)
        val app = context.applicationContext
        val current = _state.value
        var slashHex = current.customSlashHex
        var atHex = current.customAtHex
        var seeded = prefs(app).getBoolean(KEY_CUSTOM_SEEDED, false)
        if (preset == MentionUiPreset.CUSTOM && seedFrom != null && !seeded) {
            slashHex = seedFrom.slash.toMentionHex()
            atHex = seedFrom.at.toMentionHex()
            seeded = true
        }
        val next = current.copy(preset = preset, customSlashHex = slashHex, customAtHex = atHex)
        val editor = prefs(app).edit().putString(KEY_PRESET, preset.name)
        if (preset == MentionUiPreset.CUSTOM && seeded) {
            editor.putString(KEY_CUSTOM_SLASH_COLOR, slashHex)
                .putString(KEY_CUSTOM_AT_COLOR, atHex)
                .putBoolean(KEY_CUSTOM_SEEDED, true)
        }
        editor.apply()
        _state.value = next
    }

    /**
     * 设置某一类调用的自定义颜色（`#RRGGBB` / `RRGGBB`，非法输入忽略）。
     * 任意修改都会把预设切到 [MentionUiPreset.CUSTOM]；从预设切过来时，另一类颜色沿用 [seedFrom] 的当前值。
     */
    @Synchronized
    fun setCustomColor(
        context: Context,
        kind: MentionKind,
        hex: String,
        seedFrom: MentionVisuals? = null,
    ) {
        val normalized = normalizeMentionHexColor(hex) ?: return
        init(context)
        val app = context.applicationContext
        val current = _state.value
        var slashHex = current.customSlashHex
        var atHex = current.customAtHex
        if (current.preset != MentionUiPreset.CUSTOM && seedFrom != null) {
            slashHex = seedFrom.slash.toMentionHex()
            atHex = seedFrom.at.toMentionHex()
        }
        when (kind) {
            MentionKind.Slash -> slashHex = normalized
            MentionKind.Mention, MentionKind.Workspace -> atHex = normalized
        }
        val next = current.copy(
            preset = MentionUiPreset.CUSTOM,
            customSlashHex = slashHex,
            customAtHex = atHex,
        )
        prefs(app).edit()
            .putString(KEY_PRESET, MentionUiPreset.CUSTOM.name)
            .putString(KEY_CUSTOM_SLASH_COLOR, slashHex)
            .putString(KEY_CUSTOM_AT_COLOR, atHex)
            .putBoolean(KEY_CUSTOM_SEEDED, true)
            .apply()
        _state.value = next
    }

    private fun read(context: Context): MentionUiState {
        val prefs = prefs(context)
        val preset = prefs.getString(KEY_PRESET, null)
            ?.let { name -> MentionUiPreset.entries.firstOrNull { it.name == name } }
            ?: MentionUiPreset.DSH
        return MentionUiState(
            preset = preset,
            enabled = prefs.getBoolean(KEY_HIGHLIGHT_ENABLED, true),
            customSlashHex = normalizeMentionHexColor(prefs.getString(KEY_CUSTOM_SLASH_COLOR, null))
                ?: MentionUiPalette.defaultCustomSlashHex,
            customAtHex = normalizeMentionHexColor(prefs.getString(KEY_CUSTOM_AT_COLOR, null))
                ?: MentionUiPalette.defaultCustomAtHex,
        )
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}

/** 规范化 hex 颜色为 `#RRGGBB`（大写）；非法返回 null。接受带或不带 `#` 的 6 位 hex。 */
fun normalizeMentionHexColor(raw: String?): String? {
    val trimmed = raw?.trim()?.removePrefix("#") ?: return null
    if (trimmed.length != 6) return null
    if (trimmed.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
    return "#${trimmed.uppercase(Locale.ROOT)}"
}

fun parseMentionHexColor(raw: String?): Color? {
    val normalized = normalizeMentionHexColor(raw) ?: return null
    val rgb = normalized.substring(1).toLong(16)
    return Color(0xFF000000L or rgb)
}

fun Color.toMentionHex(): String =
    String.format(Locale.ROOT, "#%06X", toArgb() and 0x00FFFFFF)

/** 读取偏好并解析成当前主题的 [MentionVisuals]；设置页与聊天输入框共用，随 prefs 即时刷新。 */
@Composable
fun rememberMentionVisuals(): MentionVisuals {
    val context = LocalContext.current
    remember(context) { MentionUiPrefs.init(context) }
    val state by MentionUiPrefs.state.collectAsState()
    val dark = LocalDarkMode.current
    val colorScheme = MaterialTheme.colorScheme
    return remember(state, dark, colorScheme) { state.resolveVisuals(dark, colorScheme) }
}

/**
 * 输入框内 token 变色：基于 `TextFieldState` 的输出变换（OutputTransformation）给 `/`、`@` token 加
 * `SpanStyle(color=...)`。只影响显示，不改 `TextFieldState` 文本 / selection / composition，
 * 因此不会打断 IME 组合输入、不产生撤销记录，也不影响 Enter / 候选选中发送链路。
 */
@Composable
fun rememberMentionOutputTransformation(
    pinnedMentions: State<List<PinnedMention>>,
): OutputTransformation {
    val visuals = rememberMentionVisuals()
    val visualsState = rememberUpdatedState(visuals)
    return remember(pinnedMentions) {
        OutputTransformation {
            applyMentionTextStyles(
                buffer = this,
                visuals = visualsState.value,
                pinned = pinnedMentions.value,
            )
        }
    }
}

/**
 * 把当前文本里的 `/`、`@` token 以各自颜色写成 [SpanStyle] 追加到输出变换的 buffer 上。
 * 只影响显示：不替换 buffer 文本、不改 selection / composition，因此 IME 组合输入、撤销历史与
 * `TextFieldState` 都不受影响；独立成纯函数便于单测。
 */
fun applyMentionTextStyles(
    buffer: TextFieldBuffer,
    visuals: MentionVisuals,
    pinned: List<PinnedMention>,
) {
    if (!visuals.enabled) return
    val text = buffer.toString()
    parseMentionTokens(text, pinned).forEach { token ->
        buffer.addStyle(
            SpanStyle(color = visuals.colorFor(token.kind)),
            token.start,
            token.end,
        )
    }
}
