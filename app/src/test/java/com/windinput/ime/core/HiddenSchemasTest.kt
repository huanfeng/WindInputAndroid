package com.windinput.ime.core

import org.junit.Assert.assertEquals
import org.junit.Test

class HiddenSchemasTest {
    private fun entry(id: String, active: Boolean = false) = SchemaEntry(0, id, id, "", active)

    @Test
    fun `解析与格式化互逆且忽略空白`() {
        assertEquals(setOf("a", "b"), HiddenSchemas.parse(" a, b ,,"))
        assertEquals("a,b", HiddenSchemas.format(setOf("b", "a")))
        assertEquals(emptySet<String>(), HiddenSchemas.parse(""))
    }

    @Test
    fun `隐藏的不进切换列表但正在用的保留`() {
        val list = listOf(entry("pinyin"), entry("wubi86", active = true), entry("x"))
        assertEquals(listOf("wubi86", "x"), HiddenSchemas.visible(list, setOf("pinyin", "wubi86")).map { it.id })
    }

    @Test
    fun `上移下移与相邻互换`() {
        val o = listOf("a", "b", "c")
        assertEquals(listOf("b", "a", "c"), HiddenSchemas.move(o, emptySet(), "b", -1))
        assertEquals(listOf("a", "c", "b"), HiddenSchemas.move(o, emptySet(), "b", +1))
    }

    @Test
    fun `到头挪不动`() {
        val o = listOf("a", "b")
        assertEquals(o, HiddenSchemas.move(o, emptySet(), "a", -1))
        assertEquals(o, HiddenSchemas.move(o, emptySet(), "b", +1))
        assertEquals(o, HiddenSchemas.move(o, emptySet(), "zzz", +1))
    }

    @Test
    fun `跨过隐藏的方案才算挪一位`() {
        val o = listOf("a", "h", "c")
        assertEquals(listOf("c", "h", "a"), HiddenSchemas.move(o, setOf("h"), "a", +1))
        // 后面只剩隐藏的：挪不动
        assertEquals(listOf("a", "h"), HiddenSchemas.move(listOf("a", "h"), setOf("h"), "a", +1))
    }
}
