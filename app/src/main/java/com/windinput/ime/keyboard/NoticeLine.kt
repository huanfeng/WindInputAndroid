package com.windinput.ime.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 键盘内提示：条区顶上的一行细字，与编码行同一位置、同一高度。
 *
 * 不打字时那一行是空的（工具栏图标、粘贴建议、面板顶栏都在条区里垂直居中），所以不占新高度、不挡按键；
 * 有编码时靠右、最多占一半宽。本视图不可点，触摸穿透到下面的按钮。
 */
@SuppressLint("ViewConstructor")
class NoticeLine(context: Context) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private var besidePreedit = false

    private val label = TextView(context).apply {
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.MIDDLE
        gravity = Gravity.CENTER
        // 按 dp 不按 sp，且按字体实际行高收字号：与编码行同理，系统大字体下不能被裁
        val fm = paint.fontMetrics
        val lineEm = (fm.descent - fm.ascent) / paint.textSize
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, minOf(12f, (KeyboardDimens.barPreeditDp - 2f) / lineEm))
        val pad = (8 * density).toInt()
        setPadding(pad, 0, pad, 0)
        // 底色与条区相同：盖住底下的页码、图标圆托，字才看得清
        background = GradientDrawable().apply {
            cornerRadius = 6 * density
            setColor(Palette.current.barBackground)
        }
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = INVISIBLE
    }

    init {
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
    }

    fun show(text: String?, warn: Boolean) {
        if (text == null) {
            label.visibility = INVISIBLE
            return
        }
        label.setTextColor(if (warn) warnColor() else Palette.current.text)
        if (label.text.toString() != text) label.text = text
        label.visibility = VISIBLE
    }

    /** 编码行正显示着：靠右让开编码 */
    fun setBesidePreedit(on: Boolean) {
        if (besidePreedit == on) return
        besidePreedit = on
        label.layoutParams = (label.layoutParams as LayoutParams).apply {
            gravity = if (on) Gravity.END else Gravity.CENTER_HORIZONTAL
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        label.maxWidth = if (besidePreedit) w / 2 else w
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun warnColor(): Int =
        if (Color.luminance(Palette.current.barBackground) < 0.5f) 0xFFF28B82.toInt() else 0xFFC5221F.toInt()
}
