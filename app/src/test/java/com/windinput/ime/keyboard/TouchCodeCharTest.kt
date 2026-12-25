package com.windinput.ime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 哪些键带落点交给邻键纠错：26 键小写字母、九宫格数字键；分词键与别的键不带。 */
class TouchCodeCharTest {
    @Test
    fun lettersAndKeypadDigits() {
        assertEquals('g', touchCodeChar(KeyAction.Text('g')))
        assertEquals('5', touchCodeChar(KeyAction.Keypad('5')))
    }

    @Test
    fun othersAreIgnored() {
        assertNull(touchCodeChar(KeyAction.Text('G')))
        assertNull(touchCodeChar(KeyAction.Text('，')))
        assertNull(touchCodeChar(KeyAction.Keypad('\'')))
        assertNull(touchCodeChar(KeyAction.Keypad('1')))
        assertNull(touchCodeChar(KeyAction.Space))
    }
}
