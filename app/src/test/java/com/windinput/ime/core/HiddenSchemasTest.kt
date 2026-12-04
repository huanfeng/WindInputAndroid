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
    fun `拖动后的可见顺序并回完整顺序`() {
        assertEquals(listOf("c", "a", "b"), HiddenSchemas.mergeVisibleOrder(listOf("a", "b", "c"), emptySet(), listOf("c", "a", "b")))
    }

    @Test
    fun `隐藏的方案留在原位`() {
        assertEquals(
            listOf("c", "h", "a"),
            HiddenSchemas.mergeVisibleOrder(listOf("a", "h", "c"), setOf("h"), listOf("c", "a")),
        )
    }

    @Test
    fun `数量或成员对不上时原样返回`() {
        val o = listOf("a", "b", "c")
        assertEquals(o, HiddenSchemas.mergeVisibleOrder(o, emptySet(), listOf("a", "b")))
        assertEquals(o, HiddenSchemas.mergeVisibleOrder(o, emptySet(), listOf("a", "b", "x")))
    }
}
