package me.rerere.rikkahub.virtualscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualScreenMetricsTest {
    // OPPO Pad 4 Pro: 3392x2400 @ 420dpi
    private val padW = 3392
    private val padH = 2400
    private val padDpi = 420

    @Test
    fun `default 1600 width keeps aspect and scales dpi`() {
        val m = computeVirtualDisplayMetrics(padW, padH, padDpi, 1600)
        assertEquals(1600, m.width)
        assertEquals(1132, m.height)
        assertEquals(198, m.dpi)
        // dp logical size roughly preserved: 1600/198*160 ~= 1293 vs 3392/420*160 ~= 1292
        val dpBefore = padW * 160f / padDpi
        val dpAfter = m.width * 160f / m.dpi
        assertTrue(kotlin.math.abs(dpBefore - dpAfter) < 8f)
    }

    @Test
    fun `all numeric options scale proportionally`() {
        val expected = mapOf(
            1920 to Triple(1920, 1358, 238),
            1600 to Triple(1600, 1132, 198),
            1280 to Triple(1280, 906, 158),
            1024 to Triple(1024, 725, 127),
            960 to Triple(960, 679, 120),
        )
        expected.forEach { (target, triple) ->
            val m = computeVirtualDisplayMetrics(padW, padH, padDpi, target)
            assertEquals("width for $target", triple.first, m.width)
            assertEquals("height for $target", triple.second, m.height)
            assertEquals("dpi for $target", triple.third, m.dpi)
        }
    }

    @Test
    fun `auto uses native resolution without upscaling`() {
        val auto = computeVirtualDisplayMetrics(padW, padH, padDpi, VirtualScreenSettings.AUTO_WIDTH)
        assertEquals(VirtualDisplayMetrics(padW, padH, padDpi), auto)

        // Target wider than the native screen must not upscale a phone to 1600.
        val phone = computeVirtualDisplayMetrics(1080, 2400, 440, 1600)
        assertEquals(VirtualDisplayMetrics(1080, 2400, 440), phone)
    }

    @Test
    fun `tiny or invalid inputs are clamped to sane values`() {
        val m = computeVirtualDisplayMetrics(10, 10, 10, 0)
        assertEquals(320, m.width)
        assertEquals(320, m.height)
        assertEquals(120, m.dpi)
        val scaled = computeVirtualDisplayMetrics(padW, padH, padDpi, 320)
        assertEquals(320, scaled.width)
        assertTrue(scaled.height >= 320)
    }
}
