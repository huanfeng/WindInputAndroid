package com.windinput.ime.keyboard

import android.content.Context
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.MetricAffectingSpan
import android.util.Log
import com.windinput.ime.core.DataDirs

/**
 * 字根字体：用当前方案自带的那份，方案没配时用随包的五笔 86 字根字体
 * （`schemas/wubi86/HeiTiZiGen.ttf`，电脑版同一份）。
 *
 * 拆字段里的字根是 Unicode 私用区字符，系统字体里没有，直接显示是方框；各方案的字体对同一码位
 * 画的字形也不同。只给这些字符套上字根字体，其余文字仍用系统字体——整段换字体的话汉字、标点
 * 都会变成字根字体里的字形（若有）或回落得很难看。
 *
 * 用自己的 [ZiGenSpan] 而不是系统的 `TypefaceSpan(Typeface)`：后者 API 28 才有，
 * 而本应用 minSdk 26，Android 8.x 上字根会是方框。
 */
object ZiGenFont {

    private const val TAG = "ZiGenFont"
    private const val REL_PATH = "schemas/wubi86/HeiTiZiGen.ttf"

    private var loadedPath: String? = null
    private var typeface: Typeface? = null

    /** 只留最近用的一份；加载失败也记下，不每张提示卡重读一遍文件 */
    @Synchronized
    private fun typeface(context: Context, schemeFont: String?): Typeface? {
        val path = schemeFont ?: DataDirs(context).resolveDataFile(REL_PATH)?.path ?: return null
        if (path != loadedPath) {
            typeface = runCatching { Typeface.createFromFile(path) }
                .onFailure { Log.w(TAG, "字根字体加载失败，字根将显示为方框", it) }
                .getOrNull()
            loadedPath = path
        }
        return typeface
    }

    /** 私用区：BMP 的 E000–F8FF 与补充私用区 A/B */
    fun isPua(cp: Int): Boolean = cp in 0xE000..0xF8FF || cp in 0xF0000..0x10FFFD

    /**
     * 给 [text] 里的私用区字符套上字根字体（[schemeFont] = 当前方案的字体文件）；
     * 没有私用区字符或字体不可用时原样返回
     */
    fun apply(context: Context, text: String, schemeFont: String?): CharSequence {
        if (text.codePoints().noneMatch(::isPua)) return text
        val tf = typeface(context, schemeFont) ?: return text
        val out = SpannableString(text)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            if (isPua(cp)) out.setSpan(ZiGenSpan(tf), i, i + n, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i += n
        }
        return out
    }

    /** 测量与绘制时把画笔换成指定字体；任何 API 级别都可用 */
    private class ZiGenSpan(private val tf: Typeface) : MetricAffectingSpan() {
        override fun updateDrawState(tp: TextPaint) {
            tp.typeface = tf
        }

        override fun updateMeasureState(tp: TextPaint) {
            tp.typeface = tf
        }
    }
}
