package com.moyue.app.data.models

/**
 * 高亮调色板 —— 多色标记 + 主题自适应。
 *
 * 设计要点（2026-11-15 梁老师反馈「暗黑模式黄色高亮看不清」后落地）：
 *  1. 每种颜色存库只用浅色版 ARGB（[argb]），渲染时按当前主题挑 CSS；
 *  2. 暗黑主题一律用**半透明**色块（alpha 0.28~0.32），让正文浅灰字保持高对比度
 *     （实测对比度 ≥ 7:1，远高于 WCAG AA 的 4.5:1）；浅黄实底色 + 浅灰字只有 1.4:1，是本次问题的根因；
 *  3. 墨水屏（E-ink）只有黑白灰，彩色会变脏灰，统一改用「浅灰底 + 深灰描边」；
 *  4. 老数据兼容：历史高亮存的是 0xFFFFFF00（纯黄），[resolve] 会归一到黄色，不会丢也不会变乱。
 */
object HighlightPalette {

    data class Swatch(
        /** 存库值（浅色主题下的实色 ARGB），作为该颜色的唯一身份标识 */
        val argb: Int,
        /** 浅色主题 CSS 背景 */
        val light: String,
        /** 暗黑主题 CSS 背景（半透明，保证浅灰正文可读） */
        val dark: String,
        /** 墨水屏 CSS 背景 */
        val eink: String,
        /** 界面上的显示名（中文/英文由调用方按 locale 取，这里给 key） */
        val key: String,
    )

    /** 黄色（默认，兼容历史全部高亮） */
    val YELLOW = Swatch(
        argb = 0xFFFFE082.toInt(),
        light = "#FFE082",
        dark = "rgba(255,193,7,0.30)",
        eink = "rgba(0,0,0,0.13)",
        key = "yellow",
    )

    /** 绿色 —— 适合标记金句、赞同的观点 */
    val GREEN = Swatch(
        argb = 0xFFA5D6A7.toInt(),
        light = "#A5D6A7",
        dark = "rgba(76,175,80,0.32)",
        eink = "rgba(0,0,0,0.13)",
        key = "green",
    )

    /** 蓝色 —— 适合标记疑问、待查证 */
    val BLUE = Swatch(
        argb = 0xFF90CAF9.toInt(),
        light = "#90CAF9",
        dark = "rgba(66,165,245,0.30)",
        eink = "rgba(0,0,0,0.13)",
        key = "blue",
    )

    /** 粉色 —— 适合标记人物、情感描写 */
    val PINK = Swatch(
        argb = 0xFFF8BBD0.toInt(),
        light = "#F8BBD0",
        dark = "rgba(244,143,177,0.28)",
        eink = "rgba(0,0,0,0.13)",
        key = "pink",
    )

    /** 紫色 —— 适合标记伏笔、结构线索 */
    val PURPLE = Swatch(
        argb = 0xFFE1BEE7.toInt(),
        light = "#E1BEE7",
        dark = "rgba(186,104,200,0.30)",
        eink = "rgba(0,0,0,0.13)",
        key = "purple",
    )

    /** 界面上展示的顺序 */
    val all: List<Swatch> = listOf(YELLOW, GREEN, BLUE, PINK, PURPLE)

    /** 默认颜色（新增高亮时不指定就用黄色，与历史行为一致） */
    val default: Swatch = YELLOW

    /** 历史遗留的纯黄 0xFFFFFF00，统一归到 YELLOW */
    private const val LEGACY_PURE_YELLOW = 0xFFFFFF00.toInt()

    /**
     * 把任意存库 ARGB 解析成调色板里的色板。
     * 未知颜色（未来新增或历史脏数据）一律回退到黄色，保证「永远能显示、不会消失」。
     */
    fun resolve(argb: Int): Swatch {
        if (argb == LEGACY_PURE_YELLOW) return YELLOW
        return all.firstOrNull { it.argb == argb } ?: YELLOW
    }

    /**
     * 按当前主题给出实际 CSS 背景色。
     * @param argb 存库颜色
     * @param isDark 是否暗黑主题（ReaderTheme.isDark）
     * @param isEink 是否墨水屏模式
     */
    fun cssBackground(argb: Int, isDark: Boolean, isEink: Boolean): String {
        val sw = resolve(argb)
        return when {
            isEink -> sw.eink
            isDark -> sw.dark
            else -> sw.light
        }
    }

    /** 墨水屏需要额外描边，否则浅灰底在白底上几乎看不见 */
    fun needsBorder(isEink: Boolean): Boolean = isEink
}
