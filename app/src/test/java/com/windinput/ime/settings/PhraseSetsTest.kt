package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.wind_android.PhraseLibInfo

class PhraseSetsTest {

    private fun lib(name: String, enabled: Boolean = true) =
        PhraseLibInfo(name = name, enabled = enabled, entries = 1u, offSchemas = emptyList(), broken = false)

    @Test
    fun summaryTellsStateFirst() {
        assertEquals("24 条", phraseSetSummary(24u, enabled = true, broken = false))
        assertEquals("已关闭 · 24 条", phraseSetSummary(24u, enabled = false, broken = false))
        assertEquals("文件有误，读不出内容", phraseSetSummary(0u, enabled = true, broken = true))
    }

    /** 平时不列分库卡；默认库被关掉时要列，否则手机上找不到地方开回来 */
    @Test
    fun libsShownOnlyWhenThereIsSomethingToManage() {
        assertFalse(showPhraseLibs(listOf(lib(""))))
        assertTrue(showPhraseLibs(listOf(lib("", enabled = false))))
        assertTrue(showPhraseLibs(listOf(lib(""), lib("工作"))))
    }

    /** 分库可以叫任何名字，路由值不能与别的详情页撞 */
    @Test
    fun detailRoutesDoNotCollide() {
        assertTrue(isPhraseSetDetail(phraseGroupDetail("datetime")))
        assertTrue(isPhraseSetDetail(phraseLibDetail("")))
        assertFalse(isPhraseSetDetail(DETAIL_QUICK_SOURCES))
        assertFalse(isPhraseSetDetail(null))
    }
}
