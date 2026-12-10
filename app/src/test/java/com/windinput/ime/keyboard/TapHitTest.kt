package com.windinput.ime.keyboard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 点按漂移判定（B4：「手指碰到字母却没上屏」）。
 *
 * 此前手指一出按下键的矩形、落进键缝就按「同行最近键」重判，只要换了键就 cancelPress——
 * 快打时拇指滚动几像素就足以让一次点按整个丢掉。现在以按下键为准，加键缝一半 + touchSlop 的容差。
 */
class TapHitTest {
    // 按下的键：x 100..140、y 200..250；键缝 6px、touchSlop 24px => 容差 27px
    private val rect = TapHit.Rect(100f, 200f, 140f, 250f)
    private val margin = TapHit.margin(gapPx = 6f, slopPx = 24f)
    private val swipeThreshold = 80f

    @Test
    fun margin_is_half_gap_plus_slop() {
        assertTrue(margin == 27f)
    }

    @Test
    fun inside_key_is_within_zone() {
        assertTrue(TapHit.withinTapZone(rect, 120f, 225f, margin))
    }

    @Test
    fun drift_into_gap_toward_neighbour_still_counts_as_same_key() {
        // 出键右沿 10px：旧逻辑会按同行最近键改判成右邻键并取消
        assertTrue(TapHit.withinTapZone(rect, 150f, 225f, margin))
    }

    @Test
    fun drift_beyond_margin_leaves_the_zone() {
        assertFalse(TapHit.withinTapZone(rect, 140f + margin + 1f, 225f, margin))
        assertFalse(TapHit.withinTapZone(rect, 120f, 250f + margin + 1f, margin))
    }

    @Test
    fun small_drift_does_not_cancel_the_tap() {
        assertFalse(TapHit.shouldCancelOnMove(rect, 150f, 225f, margin, dyUp = 0f, swipeThresholdPx = swipeThreshold))
    }

    @Test
    fun clear_slide_to_another_key_cancels() {
        assertTrue(TapHit.shouldCancelOnMove(rect, 200f, 225f, margin, dyUp = 0f, swipeThresholdPx = swipeThreshold))
    }

    @Test
    fun upward_move_toward_swipe_never_cancels_here() {
        // 上滑意图（dy 已过阈值一半）由上滑气泡那条路接管，不在这里取消
        assertFalse(TapHit.shouldCancelOnMove(rect, 200f, 120f, margin, dyUp = 40f, swipeThresholdPx = swipeThreshold))
    }

    @Test
    fun slide_down_out_of_key_cancels() {
        assertTrue(TapHit.shouldCancelOnMove(rect, 120f, 250f + margin + 5f, margin, dyUp = -60f, swipeThresholdPx = swipeThreshold))
    }
}

/** 缝里的点归到「矩形边距离最近」的键（可点范围比画出来的键大一圈）。 */
class TapHitNearestTest {
    // 一行：窄键 A(0..40)、宽键 空格(46..246)、窄键 B(252..292)；键缝 6px，行 y 0..50
    private val a = TapHit.Rect(0f, 0f, 40f, 50f)
    private val space = TapHit.Rect(46f, 0f, 246f, 50f)
    private val b = TapHit.Rect(252f, 0f, 292f, 50f)
    private val row = listOf(a, space, b)

    @Test
    fun inside_a_key_is_that_key() {
        assertTrue(TapHit.nearest(row, 100f, 25f) == 1)
    }

    @Test
    fun gap_next_to_wide_key_goes_to_the_nearer_edge_not_the_nearer_center() {
        // 缝 40..46 内偏宽键的一侧：按中心算会归窄键 A（中心 20 比空格中心 146 近得多），按边算归空格
        assertTrue(TapHit.nearest(row, 44f, 25f) == 1)
        assertTrue(TapHit.nearest(row, 41f, 25f) == 0)
    }

    @Test
    fun point_far_in_the_edge_padding_goes_to_the_end_key() {
        assertTrue(TapHit.nearest(row, -30f, 25f) == 0)
        assertTrue(TapHit.nearest(row, 330f, 25f) == 2)
    }

    @Test
    fun tall_key_spanning_two_rows_wins_the_gap_beside_its_lower_half() {
        // 右侧回车键跨两行（y 0..106），同一列左边是第 2 行的普通键 c（y 56..106）
        val c = TapHit.Rect(0f, 56f, 40f, 106f)
        val enter = TapHit.Rect(46f, 0f, 86f, 106f)
        assertTrue(TapHit.nearest(listOf(c, enter), 44f, 90f) == 1)
    }

    @Test
    fun vertical_gap_between_rows_goes_to_the_nearer_row() {
        val upper = TapHit.Rect(0f, 0f, 40f, 50f)
        val lower = TapHit.Rect(0f, 56f, 40f, 106f)
        assertTrue(TapHit.nearest(listOf(upper, lower), 20f, 51f) == 0)
        assertTrue(TapHit.nearest(listOf(upper, lower), 20f, 55f) == 1)
    }

    @Test
    fun no_keys_returns_minus_one() {
        assertTrue(TapHit.nearest(emptyList(), 0f, 0f) == -1)
    }
}
