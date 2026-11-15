package com.moyue.app.data.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * 高亮调色板测试 —— 重点守住两件事：
 *  1. 历史数据兼容：老高亮存的 0xFFFFFF00 必须归到黄色，不能消失、不能变乱；
 *  2. 暗黑可读性：所有颜色的暗黑版与正文浅灰 (#CCCCCC) 的对比度必须 ≥ 4.5:1（WCAG AA）。
 *
 * 背景：2026-11-15 梁老师反馈「暗黑模式下黄色高亮看不清」，
 * 实测旧方案（浅黄 #FFE082 实底 + #CCCCCC 字）对比度只有 1.24:1，远低于 4.5:1 下限。
 */
class HighlightPaletteTest {

    // ── 历史兼容 ──────────────────────────────────────

    @Test
    fun `legacy pure yellow maps to YELLOW`() {
        // 历史高亮全部存的是 0xFFFFFF00（纯黄）
        assertEquals(HighlightPalette.YELLOW, HighlightPalette.resolve(0xFFFFFF00.toInt()))
    }

    @Test
    fun `unknown color falls back to YELLOW instead of disappearing`() {
        // 未来新增颜色或脏数据，必须回退到黄色，保证「永远能显示」
        assertEquals(HighlightPalette.YELLOW, HighlightPalette.resolve(0xFF123456.toInt()))
        assertEquals(HighlightPalette.YELLOW, HighlightPalette.resolve(0))
    }

    @Test
    fun `all palette colors resolve to themselves`() {
        HighlightPalette.all.forEach { sw ->
            assertEquals(sw, HighlightPalette.resolve(sw.argb))
        }
    }

    @Test
    fun `palette has five distinct colors`() {
        assertEquals(5, HighlightPalette.all.size)
        assertEquals(5, HighlightPalette.all.map { it.argb }.toSet().size)
    }

    // ── 主题分派 ──────────────────────────────────────

    @Test
    fun `light theme uses solid light color`() {
        assertEquals("#FFE082", HighlightPalette.cssBackground(HighlightPalette.YELLOW.argb, isDark = false, isEink = false))
    }

    @Test
    fun `dark theme uses semi transparent color`() {
        val css = HighlightPalette.cssBackground(HighlightPalette.YELLOW.argb, isDark = true, isEink = false)
        assertTrue("暗黑版必须是半透明 rgba，实际=$css", css.startsWith("rgba("))
    }

    @Test
    fun `eink theme uses neutral gray for every color`() {
        // 墨水屏只有黑白灰，彩色会变脏灰，所有颜色统一走浅灰底
        val backgrounds = HighlightPalette.all.map {
            HighlightPalette.cssBackground(it.argb, isDark = false, isEink = true)
        }.toSet()
        assertEquals(1, backgrounds.size)
        assertTrue(backgrounds.first().startsWith("rgba(0,0,0,"))
    }

    @Test
    fun `eink needs border`() {
        assertTrue(HighlightPalette.needsBorder(isEink = true))
        assertTrue(!HighlightPalette.needsBorder(isEink = false))
    }

    // ── 可读性（核心回归防线）────────────────────────

    /** sRGB 相对亮度，WCAG 2.1 定义 */
    private fun channelLum(c: Double): Double {
        val v = c / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun relativeLuminance(r: Double, g: Double, b: Double): Double =
        0.2126 * channelLum(r) + 0.7152 * channelLum(g) + 0.0722 * channelLum(b)

    private fun contrastRatio(fg: Triple<Int, Int, Int>, bg: Triple<Double, Double, Double>): Double {
        val l1 = relativeLuminance(fg.first.toDouble(), fg.second.toDouble(), fg.third.toDouble())
        val l2 = relativeLuminance(bg.first, bg.second, bg.third)
        val hi = max(l1, l2)
        val lo = min(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    /** 把 rgba 叠加到不透明底色上，得到实际呈现的背景色 */
    private fun blend(fg: Triple<Int, Int, Int>, alpha: Double, bg: Triple<Int, Int, Int>): Triple<Double, Double, Double> =
        Triple(
            alpha * fg.first + (1 - alpha) * bg.first,
            alpha * fg.second + (1 - alpha) * bg.second,
            alpha * fg.third + (1 - alpha) * bg.third,
        )

    private fun parseRgba(css: String): Pair<Triple<Int, Int, Int>, Double> {
        val nums = Regex("""[\d.]+""").findAll(css).map { it.value }.toList()
        return Triple(nums[0].toInt(), nums[1].toInt(), nums[2].toInt()) to nums[3].toDouble()
    }

    @Test
    fun `dark theme highlights keep readable contrast against dark background`() {
        // ReaderTheme.DARK: bg #1A1A1A, text #CCCCCC
        val darkBg = Triple(0x1A, 0x1A, 0x1A)
        val darkText = Triple(0xCC, 0xCC, 0xCC)

        HighlightPalette.all.forEach { sw ->
            val (rgb, alpha) = parseRgba(sw.dark)
            val actualBg = blend(rgb, alpha, darkBg)
            val ratio = contrastRatio(darkText, actualBg)
            assertTrue(
                "颜色 ${sw.key} 在暗黑主题下对比度仅 %.2f:1，低于 4.5:1".format(ratio),
                ratio >= 4.5
            )
        }
    }

    @Test
    fun `light theme highlights keep readable contrast against light background`() {
        val lightBg = Triple(255, 255, 255)
        val lightText = Triple(0x1A, 0x1A, 0x1A)

        HighlightPalette.all.forEach { sw ->
            val hex = sw.light.removePrefix("#")
            val rgb = Triple(
                hex.substring(0, 2).toInt(16),
                hex.substring(2, 4).toInt(16),
                hex.substring(4, 6).toInt(16),
            )
            val ratio = contrastRatio(
                lightText,
                Triple(rgb.first.toDouble(), rgb.second.toDouble(), rgb.third.toDouble())
            )
            assertTrue(
                "颜色 ${sw.key} 在浅色主题下对比度仅 %.2f:1，低于 4.5:1".format(ratio),
                ratio >= 4.5
            )
        }
    }

    @Test
    fun `old solid yellow in dark theme was indeed unreadable`() {
        // 固化历史结论：旧方案 #FFE082 实底 + #CCCCCC 字只有约 1.24:1，这就是本次问题的根因。
        // 该断言防止有人「顺手」把暗黑版改回实色浅黄。
        val oldBg = Triple(0xFF.toDouble(), 0xE0.toDouble(), 0x82.toDouble())
        val ratio = contrastRatio(Triple(0xCC, 0xCC, 0xCC), oldBg)
        assertTrue("旧方案对比度应低于 2:1，实际 %.2f".format(ratio), ratio < 2.0)
    }
}
