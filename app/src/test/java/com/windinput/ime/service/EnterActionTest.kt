package com.windinput.ime.service

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnterActionTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private val multi = text or InputType.TYPE_TEXT_FLAG_MULTI_LINE

    @Test
    fun singleLinePerformsDeclaredAction() {
        for (a in listOf(EditorInfo.IME_ACTION_SEARCH, EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_SEND)) {
            assertTrue(EnterAction.performs(text, a))
        }
        assertFalse(EnterAction.performs(text, EditorInfo.IME_ACTION_NONE))
        assertFalse(EnterAction.performs(text, EditorInfo.IME_ACTION_UNSPECIFIED))
    }

    /** 搜索框带着多行标志、又没声明回车不执行动作：按搜索 */
    @Test
    fun multiLineSearchFieldSearches() {
        assertTrue(EnterAction.performs(multi, EditorInfo.IME_ACTION_SEARCH))
        assertTrue(EnterAction.performs(multi, EditorInfo.IME_ACTION_GO))
    }

    @Test
    fun multiLineOtherActionsInsertNewline() {
        for (a in listOf(EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_DONE, EditorInfo.IME_ACTION_SEND)) {
            assertFalse(EnterAction.performs(multi, a))
        }
    }

    @Test
    fun noEnterActionFlagAlwaysWins() {
        val flag = EditorInfo.IME_FLAG_NO_ENTER_ACTION
        assertFalse(EnterAction.performs(text, EditorInfo.IME_ACTION_SEARCH or flag))
        assertFalse(EnterAction.performs(multi, EditorInfo.IME_ACTION_SEARCH or flag))
    }
}
