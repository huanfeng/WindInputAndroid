package com.windinput.ime.keyboard

import com.windinput.ime.core.UiEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeQueueTest {

    private val q = NoticeQueue()

    private fun clip(from: String = "desk") = Notice(NoticeKind.MESSAGE, "1 $from", "text:$from") { "$it $from" }
    private fun done(t: String = "已加词") = Notice(NoticeKind.DONE, t)
    private fun problem(t: String = "接收失败") = Notice(NoticeKind.PROBLEM, t)

    @Test
    fun showsThenExpires() {
        q.offer(done(), 0)
        assertEquals("已加词", q.text)
        assertEquals(2_000L, q.wakeAt)
        q.tick(1_999)
        assertEquals("已加词", q.text)
        q.tick(2_000)
        assertNull(q.text)
        assertNull(q.wakeAt)
    }

    @Test
    fun resultReplacesResultAndShowsWhileComposing() {
        q.setComposing(true, 0)
        q.offer(done("a"), 0)
        q.offer(Notice(NoticeKind.FAILED, "b"), 100)
        assertEquals("b", q.text)
        assertTrue(q.warn)
    }

    @Test
    fun messageWaitsForComposingAndGoesStale() {
        q.setComposing(true, 0)
        q.offer(clip(), 0)
        assertNull(q.text)
        q.setComposing(false, 5_000)
        assertEquals("1 desk", q.text)

        val late = NoticeQueue()
        late.setComposing(true, 0)
        late.offer(clip(), 0)
        late.setComposing(false, 10_001)
        assertNull(late.text)
    }

    @Test
    fun problemWaitsForComposingWithoutGoingStale() {
        q.setComposing(true, 0)
        q.offer(problem(), 0)
        q.offer(clip(), 10) // 等待位上的问题不被消息顶掉
        assertNull(q.text)
        q.setComposing(false, 50_000)
        assertEquals("接收失败", q.text)
        assertTrue(q.warn)
    }

    @Test
    fun startingToTypeHidesBackgroundNoticeUntilIdle() {
        q.offer(problem(), 0)
        q.setComposing(true, 500)
        assertNull(q.text)
        q.setComposing(false, 3_000)
        assertEquals("接收失败", q.text)
    }

    @Test
    fun displacedProblemComesBackAfterResult() {
        q.offer(problem(), 0)
        q.offer(done(), 100)
        assertEquals("已加词", q.text)
        assertFalse(q.warn)
        q.tick(2_100)
        assertEquals("接收失败", q.text)
    }

    @Test
    fun messageWaitsBehindProblemAndProblemReplacesMessage() {
        q.offer(clip(), 0)
        q.offer(problem(), 100)
        assertEquals("接收失败", q.text)
        q.offer(clip("pad"), 200)
        assertEquals("接收失败", q.text)
        q.tick(4_100)
        assertEquals("1 pad", q.text)
    }

    @Test
    fun sameGroupCountsInPlace() {
        q.offer(clip(), 0)
        q.offer(clip(), 1_000)
        q.offer(clip(), 2_000)
        assertEquals("3 desk", q.text)
        assertEquals(4_500L, q.wakeAt)
    }

    @Test
    fun sameGroupSoonAfterStaysQuietAndIsCountedNextTime() {
        q.offer(clip(), 0)
        q.tick(2_500)
        q.offer(clip(), 4_000)
        q.offer(clip(), 8_000)
        assertNull(q.text)
        q.offer(clip(), 12_000)
        assertEquals("3 desk", q.text)
    }

    /** 一直有消息来：不能一直挂着 */
    @Test
    fun steadyStreamDoesNotStayForever() {
        for (t in 0L..11_000L step 1_000) q.offer(clip(), t)
        val shownPerWindow = q.wakeAt
        assertTrue(shownPerWindow == null || shownPerWindow <= 22_000)
        q.tick(9_999_999)
        assertNull(q.text)
        val s = NoticeQueue()
        for (t in 0L..9_000L step 1_000) s.offer(clip(), t)
        assertEquals(10_000L, s.wakeAt)
    }

    @Test
    fun differentDevicesAreNotMerged() {
        q.offer(clip(), 0)
        q.offer(clip("pad"), 100)
        assertEquals("1 pad", q.text)
    }

    @Test
    fun sameProblemReportedOncePerMinuteButFailuresAlwaysAnswer() {
        q.offer(problem(), 0)
        q.tick(4_000)
        q.offer(problem(), 30_000)
        assertNull(q.text)
        q.offer(problem(), 60_000)
        assertEquals("接收失败", q.text)

        val f = NoticeQueue()
        for (t in listOf(0L, 5_000L)) {
            f.offer(Notice(NoticeKind.FAILED, "没有可用的语音输入法"), t)
            assertEquals("没有可用的语音输入法", f.text)
            f.tick(t + 4_000)
            assertNull(f.text)
        }
    }

    @Test
    fun hidingDropsMessagesButKeepsUnseenProblem() {
        q.setComposing(true, 0)
        q.offer(clip(), 0)
        q.onHidden()
        q.tick(100)
        assertNull(q.text)

        q.setComposing(true, 200)
        q.offer(problem(), 200)
        q.onHidden()
        q.tick(20_000)
        assertEquals("接收失败", q.text)
    }

    @Test
    fun dismissOnlyMatchingText() {
        q.offer(done("正在取图片…"), 0)
        q.dismiss("别的", 10)
        assertEquals("正在取图片…", q.text)
        q.dismiss("正在取图片…", 20)
        assertNull(q.text)
    }

    // ── 引擎提示：只看核心给的类别 ──

    @Test
    fun engineNoticeFollowsKindNotText() {
        fun conv(k: UiEvent.Notice.Kind, t: String) = EngineNotice.toNotice(UiEvent.Notice(k, t))
        assertNull(conv(UiEvent.Notice.Kind.STATUS, "五笔86 。"))
        assertEquals(NoticeKind.DONE, conv(UiEvent.Notice.Kind.SUCCESS, "已加词：失败")?.kind)
        assertEquals(NoticeKind.DONE, conv(UiEvent.Notice.Kind.INFO, "正在建立词库索引…")?.kind)
        assertEquals(NoticeKind.FAILED, conv(UiEvent.Notice.Kind.ERROR, "五笔86加载失败")?.kind)
        assertEquals("配置文件语法错误", conv(UiEvent.Notice.Kind.ERROR, "配置文件语法错误\n/a/b.toml")?.text)
        assertNull(conv(UiEvent.Notice.Kind.INFO, "  \n"))
    }
}
