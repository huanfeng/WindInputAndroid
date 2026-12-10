package com.windinput.ime.keyboard

/**
 * 「有候选时，触屏逗号 / 句号选候选」设置（`ui.android.touch_select_keys`）→ 核心的触屏按键绑定文本。
 *
 * 设置是几档预设，核心收的是通用的「键=动作」绑定（`wind-mobile` 的 `touch_bindings`），预设只在这一处翻译。
 * 以后键位自定义支持改「点按」，直接产出同样的绑定文本即可，核心不用动。
 */
object TouchSelectKeys {
    const val KEY = "ui.android.touch_select_keys"
    const val OFF = "off"

    /** 预设 → 绑定文本；认不出的值当「关」 */
    fun bindings(preset: String?): String = when (preset) {
        "comma" -> ",=select:2"
        "period" -> ".=select:2"
        "comma_period" -> ",=select:2 .=select:3"
        else -> ""
    }
}
