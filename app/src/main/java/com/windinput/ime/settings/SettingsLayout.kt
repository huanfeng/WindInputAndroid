package com.windinput.ime.settings

/**
 * 设置页大屏分栏的规则（纯逻辑，鸿蒙 settings/SettingsLayout.ets 同名对应）。
 *
 * 平板 / 鸿蒙 PC 宽窗口：左栏常驻首页（一级页列表），右栏是当前一级页及其下钻。手机任何方向都不分栏。
 * 分栏时右栏不能空：路由在首页时右栏显示 [defaultPage]，但这只是显示，不写进路由——
 * 于是「首页 → 变宽 → 变窄」仍回到首页。
 */
internal object SettingsLayout {
    const val SPLIT_MIN_WIDTH = 600
    const val NAV_WIDTH = 300
    const val NAV_WIDTH_WIDE = 340
    const val NAV_WIDE_AT = 1000
    const val CONTENT_MAX_WIDTH = 720

    /** [largeDevice]：不是手机（安卓 smallestScreenWidthDp ≥ 600）；[widthDp]：当前窗口宽 */
    fun split(largeDevice: Boolean, widthDp: Int): Boolean = largeDevice && widthDp >= SPLIT_MIN_WIDTH

    fun navWidth(widthDp: Int): Int = if (widthDp >= NAV_WIDE_AT) NAV_WIDTH_WIDE else NAV_WIDTH

    /** 首页上第一个一级页 */
    fun defaultPage(pages: List<SettingPage>): String? =
        pages.firstOrNull { it.segment != SettingsManifest.HIDDEN_SEGMENT }?.id

    /** 实际显示的一级页：分栏且在首页时补上默认页 */
    fun displayPage(split: Boolean, page: String?, defaultPage: String?): String? =
        if (split && page == null) defaultPage else page

    /** 标题栏返回箭头：分栏时右栏根页（深度 1）没有 */
    fun showBack(split: Boolean, depth: Int): Boolean = depth > (if (split) 1 else 0)
}
