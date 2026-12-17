package me.rerere.rikkahub.virtualscreen

import android.content.Context
import kotlin.math.roundToInt

/**
 * 虚拟屏独立的设备偏好：分辨率档位与最多同时虚拟屏数。
 *
 * 故意不放进 Settings.kt：这些是跟屏幕硬件/内存相关的性能参数，改动不需要触发整个
 * Settings DataStore 的迁移；它们也不参与聊天配置的备份/同步。
 */
object VirtualScreenSettings {
    /** 0 = Auto，按设备原生分辨率（不缩放）。 */
    const val AUTO_WIDTH = 0
    const val DEFAULT_WIDTH = 1600
    const val DEFAULT_MAX_SESSIONS = 2
    const val MIN_SESSIONS = 1
    const val MAX_SESSIONS = 4

    /** 可选分辨率：0 = 原生（Auto），其余为虚拟屏目标宽度 px。 */
    val WIDTH_OPTIONS: List<Int> = listOf(AUTO_WIDTH, 1920, DEFAULT_WIDTH, 1280, 1024, 960)

    private const val PREFS_NAME = "airko_virtual_screen_prefs"
    private const val KEY_WIDTH = "resolution_width"
    private const val KEY_MAX_SESSIONS = "max_sessions"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun targetWidth(context: Context): Int {
        val stored = prefs(context).getInt(KEY_WIDTH, DEFAULT_WIDTH)
        return if (stored in WIDTH_OPTIONS) stored else DEFAULT_WIDTH
    }

    fun setTargetWidth(context: Context, width: Int) {
        val safe = if (width in WIDTH_OPTIONS) width else DEFAULT_WIDTH
        // commit() 而非 apply()：设置页随即可能新建虚拟屏，需要保证读到新值。
        prefs(context).edit().putInt(KEY_WIDTH, safe).commit()
    }

    fun maxSessions(context: Context): Int =
        prefs(context).getInt(KEY_MAX_SESSIONS, DEFAULT_MAX_SESSIONS).coerceIn(MIN_SESSIONS, MAX_SESSIONS)

    fun setMaxSessions(context: Context, count: Int) {
        prefs(context).edit().putInt(KEY_MAX_SESSIONS, count.coerceIn(MIN_SESSIONS, MAX_SESSIONS)).commit()
    }

    fun widthLabel(width: Int): String = if (width == AUTO_WIDTH) "自动" else "宽 $width px"
}

/**
 * 纯缩放函数（便于 JVM 单测）：[targetWidth] <= 0 或 >= 原生宽度时直接使用原生分辨率；
 * 否则保持原生宽高比缩到 [targetWidth]，DPI 同比例缩放，dp 逻辑尺寸基本不变。
 * 例如 3392×2400@420dpi、target=1600 → 1600×1132@198dpi。
 */
fun computeVirtualDisplayMetrics(
    nativeWidth: Int,
    nativeHeight: Int,
    nativeDpi: Int,
    targetWidth: Int,
): VirtualDisplayMetrics {
    val nw = nativeWidth.coerceAtLeast(320)
    val nh = nativeHeight.coerceAtLeast(320)
    val baseDpi = nativeDpi.coerceAtLeast(120)
    if (targetWidth <= 0 || targetWidth >= nw) {
        return VirtualDisplayMetrics(width = nw, height = nh, dpi = baseDpi)
    }
    val scale = targetWidth.toFloat() / nw
    return VirtualDisplayMetrics(
        width = targetWidth,
        height = (nh * scale).roundToInt().coerceAtLeast(320),
        dpi = (baseDpi * scale).roundToInt().coerceAtLeast(120),
    )
}
