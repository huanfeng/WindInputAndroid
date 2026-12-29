package com.windinput.ime.service

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** 回车键在当前输入框里做什么 */
object EnterAction {

    /**
     * 回车是否应执行编辑器动作（而非换行）。**键面标签与按下的行为共用这一个判据**，分成两处判必然漂移。
     *
     * - `IME_FLAG_NO_ENTER_ACTION`：宿主明确声明回车不执行动作。系统的多行输入框会自动带上它。
     * - 带多行标志却没有上面那个声明的：只认搜索、前往。不少应用的搜索框带着多行标志，要的就是搜索；
     *   「下一项」「完成」在多行框里只是系统按表单位置给的，回车仍应换行。
     */
    fun performs(inputType: Int, imeOptions: Int): Boolean {
        if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return false
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        if (isMultiLine(inputType)) {
            return action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_GO
        }
        return action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
    }

    /** 多行标志只对文本类有意义：别的类别里同一位是另外的标志 */
    private fun isMultiLine(inputType: Int): Boolean =
        inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0
}
