package com.windinput.ime.core

import com.windinput.ime.core.TransferBoard.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 互传列表：待确认的先后、进度与状态的拼接、迟到消息、保活判定与兜底收尾 */
class TransferBoardTest {

    private fun board() = TransferBoard()

    /** 待确认按到达先后列出；列表本身新到旧；同一 id 重复报来不重复 */
    @Test
    fun awaitingKeepsArrivalOrder() {
        val b = board()
        b.onPending("a", "书房", "a.zip", 30, 1000, false, 0)
        b.onPending("b", "书房", "b.exe", 1, 1000, true, 1)
        b.onPending("a", "书房", "a.zip", 30, 2000, false, 2)
        assertEquals(listOf("a", "b"), b.awaiting().map { it.id })
        assertEquals(listOf("b", "a"), b.items().map { it.id })
        assertEquals(2000L, b.get("a")!!.expiresAtMs)
        assertTrue(b.get("b")!!.risky)
        assertTrue(b.holdsEngine())
        assertEquals(0, b.activeCount())
    }

    /** 接受后：进度推进、清掉作废时刻；完成后不再保活，迟到的进度与状态都不让它复活 */
    @Test
    fun progressAndStateLifecycle() {
        val b = board()
        b.onPending("a", "书房", "a.zip", 100, 1000, false, 0)
        assertTrue(b.onState("a", State.ACTIVE, "", "a.zip", 100, "书房", false, 1))
        assertTrue(b.onProgress("a", 40, 100, 2))
        assertEquals(40L, b.get("a")!!.done)
        assertEquals(0L, b.get("a")!!.expiresAtMs)
        assertEquals(1, b.activeCount())
        assertEquals(40L to 100L, b.activeProgress())
        assertTrue(b.onState("a", State.DONE, "", "a.zip", 100, "书房", false, 3))
        assertEquals(100L, b.get("a")!!.done)
        assertFalse(b.holdsEngine())
        assertFalse(b.onProgress("a", 50, 100, 4))
        assertFalse(b.onState("a", State.FAILED, "迟到", "a.zip", 100, "书房", false, 5))
        assertEquals(State.DONE, b.get("a")!!.state)
    }

    /** 自动接收的文件没有待确认：第一次见到就是状态事件，凭它列出；不认得的进度不建条目 */
    @Test
    fun autoAcceptedAppearsFromStateOnly() {
        val b = board()
        assertFalse(b.onProgress("x", 1, 2, 0))
        assertNull(b.get("x"))
        b.onState("x", State.ACTIVE, "", "说明.pdf", 2, "书房", false, 0)
        assertEquals("说明.pdf", b.get("x")!!.name)
        assertFalse(b.get("x")!!.awaitingUser)
        assertTrue(b.onProgress("x", 1, 2, 1))
    }

    /** 发出的：回执后先记一条等对方的，之后由核心的状态接上（不覆盖名字） */
    @Test
    fun sentPlaceholderThenEngineState() {
        val b = board()
        b.onSent("m", "报告.pdf", 9, "书房", 0)
        val p = b.get("m")!!
        assertTrue(p.outgoing)
        assertEquals(State.PENDING, p.state)
        assertFalse(p.awaitingUser)
        assertTrue(b.awaiting().isEmpty())
        assertTrue(b.holdsEngine())
        b.onState("m", State.REJECTED, "对方已拒绝", "", 0, "", true, 1)
        val r = b.get("m")!!
        assertEquals("报告.pdf", r.name)
        assertEquals(9L, r.size)
        assertEquals("对方已拒绝", r.reason)
        assertFalse(b.holdsEngine())
        // 回执晚于状态到达：不覆盖已有的
        b.onState("n", State.ACTIVE, "", "c.bin", 5, "书房", true, 2)
        b.onSent("n", "c.bin", 5, "书房", 3)
        assertEquals(State.ACTIVE, b.get("n")!!.state)
    }

    /** 兜底：待确认过期一分钟、发出去一直没人取、传输中长时间没进度，都收成失败；正常的不动 */
    @Test
    fun sweepEndsStaleItems() {
        val b = board()
        b.onPending("p", "书房", "a.zip", 1, 10_000, false, 0)
        b.onSent("o", "b.zip", 1, "书房", 0)
        b.onState("a", State.ACTIVE, "", "c.zip", 1, "书房", false, 0)
        b.onPending("fresh", "书房", "d.zip", 1, 10_000_000, false, 0)
        assertTrue(b.sweep(10_000 + TransferBoard.EXPIRE_GRACE_MS).isEmpty())
        val gone = b.sweep(TransferBoard.STALE_OUTGOING_MS + 1)
        assertEquals(setOf("p", "o", "a"), gone.toSet())
        assertEquals(TransferBoard.REASON_EXPIRED, b.get("p")!!.reason)
        assertEquals(TransferBoard.REASON_NO_RESPONSE, b.get("o")!!.reason)
        assertEquals(TransferBoard.REASON_STALLED, b.get("a")!!.reason)
        assertEquals(State.PENDING, b.get("fresh")!!.state)
        assertTrue(b.holdsEngine())
    }

    /** 结束满一小时移除；超过条数先挤最老的已结束项，没结束的不挤 */
    @Test
    fun pruneEndedItems() {
        val b = TransferBoard(maxItems = 3)
        b.onState("e1", State.DONE, "", "1", 1, "p", false, 0)
        b.onState("e2", State.DONE, "", "2", 1, "p", false, 1)
        b.onPending("l1", "p", "3", 1, 1_000_000, false, 2)
        b.onState("l2", State.ACTIVE, "", "4", 1, "p", false, 3)
        assertNull(b.get("e1"))
        assertEquals(listOf("l2", "l1", "e2"), b.items().map { it.id })
        b.sweep(1 + TransferBoard.KEEP_ENDED_MS)
        assertNull(b.get("e2"))
    }

    /** 比登记先到的进度：先记下，发出的回执或状态到了再补上；结束了的丢掉 */
    @Test
    fun earlyProgressAppliedOnRegistration() {
        val b = board()
        assertFalse(b.onProgress("m", 30, 100, 0))
        b.onSent("m", "a.bin", 100, "书房", 1)
        assertEquals(State.ACTIVE, b.get("m")!!.state)
        assertEquals(30L, b.get("m")!!.done)
        // 状态先到也一样
        b.onProgress("n", 5, 10, 0)
        b.onState("n", State.ACTIVE, "", "b.bin", 10, "书房", false, 1)
        assertEquals(5L, b.get("n")!!.done)
        // 已结束的不补
        b.onProgress("x", 5, 10, 0)
        b.onState("x", State.FAILED, "断了", "c.bin", 10, "书房", true, 1)
        b.onSent("x", "c.bin", 10, "书房", 2)
        assertEquals(State.FAILED, b.get("x")!!.state)
    }

    /** 已结束的只放行 DONE → CANCELLED（发送方发完后对方的取消通知才到）；其余转换不动 */
    @Test
    fun onlyDoneToCancelledAfterEnd() {
        val b = board()
        b.onState("m", State.DONE, "", "a.bin", 10, "书房", true, 0)
        assertTrue(b.onState("m", State.CANCELLED, "对方已取消", "a.bin", 10, "书房", true, 1))
        assertEquals(State.CANCELLED, b.get("m")!!.state)
        assertEquals("对方已取消", b.get("m")!!.reason)
        assertFalse(b.onState("m", State.DONE, "", "a.bin", 10, "书房", true, 2))
        b.onState("f", State.FAILED, "断了", "b.bin", 10, "书房", true, 0)
        assertFalse(b.onState("f", State.CANCELLED, "", "b.bin", 10, "书房", true, 1))
        b.onState("r", State.REJECTED, "", "c.bin", 10, "书房", true, 0)
        assertFalse(b.onState("r", State.CANCELLED, "", "c.bin", 10, "书房", true, 1))
        b.onState("d", State.DONE, "", "d.bin", 10, "书房", true, 0)
        assertFalse(b.onState("d", State.FAILED, "", "d.bin", 10, "书房", true, 1))
        assertEquals(State.DONE, b.get("d")!!.state)
    }
}
