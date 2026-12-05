package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「发送到」分享入口的纯判定：MIME、文本长度、多图、转码与解码缩放。 */
class ShareInputTest {

    @Test
    fun mimeKinds() {
        assertEquals(ShareInput.Kind.IMAGE, ShareInput.kindOf("image/jpeg"))
        assertEquals(ShareInput.Kind.IMAGE, ShareInput.kindOf("IMAGE/PNG"))
        assertEquals(ShareInput.Kind.IMAGE, ShareInput.kindOf("image/*"))
        assertEquals(ShareInput.Kind.TEXT, ShareInput.kindOf("text/plain"))
        assertEquals(ShareInput.Kind.TEXT, ShareInput.kindOf("text/plain; charset=utf-8"))
        assertEquals(ShareInput.Kind.OTHER, ShareInput.kindOf("application/pdf"))
        assertEquals(ShareInput.Kind.OTHER, ShareInput.kindOf(null))
    }

    @Test
    fun textPlan() {
        assertEquals(ShareInput.Plan.Text("你好"), ShareInput.plan("text/plain", "你好", emptyList()))
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.EMPTY), ShareInput.plan("text/plain", "  \n", emptyList()))
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.EMPTY), ShareInput.plan("text/plain", null, emptyList()))
    }

    @Test
    fun textTooLongCountsUtf8Bytes() {
        val ok = "a".repeat(ShareInput.MAX_TEXT_BYTES)
        assertEquals(ShareInput.Plan.Text(ok), ShareInput.plan("text/plain", ok, emptyList()))
        assertEquals(
            ShareInput.Plan.Reject(ShareInput.Reject.TEXT_TOO_LONG),
            ShareInput.plan("text/plain", ok + "a", emptyList()),
        )
        // 汉字 3 字节：6000 个汉字 18000 字节超限，字符数却没超
        val han = "中".repeat(6000)
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.TEXT_TOO_LONG), ShareInput.plan("text/plain", han, emptyList()))
    }

    @Test
    fun imagePlanSingleAndMultiple() {
        assertEquals(ShareInput.Plan.Images(1), ShareInput.plan("image/jpeg", null, listOf("image/jpeg")))
        assertEquals(ShareInput.Plan.Images(3), ShareInput.plan("image/*", null, listOf("image/png", "image/webp", null)))
    }

    @Test
    fun imagePlanRejectsNonImageStreams() {
        assertEquals(
            ShareInput.Plan.Reject(ShareInput.Reject.UNSUPPORTED),
            ShareInput.plan("image/*", null, listOf("image/png", "application/pdf")),
        )
    }

    @Test
    fun imagePlanWithoutStreamIsEmpty() {
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.EMPTY), ShareInput.plan("image/png", null, emptyList()))
    }

    @Test
    fun imageIntentWithTextFallsBackToStreamOnly() {
        // 图片分享常附带 EXTRA_TEXT（标题、链接），以图片为准
        assertEquals(ShareInput.Plan.Images(1), ShareInput.plan("image/png", "标题", listOf("image/png")))
    }

    @Test
    fun otherMimeIsUnsupported() {
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.UNSUPPORTED), ShareInput.plan("video/mp4", null, listOf("video/mp4")))
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.UNSUPPORTED), ShareInput.plan(null, null, emptyList()))
    }

    @Test
    fun textWithStreamPrefersText() {
        assertEquals(ShareInput.Plan.Text("x"), ShareInput.plan("text/plain", "x", listOf("text/plain")))
    }

    @Test
    fun pngMagic() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 0)
        assertTrue(ShareInput.isPng(png))
        assertFalse(ShareInput.isPng(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())))
        assertFalse(ShareInput.isPng(ByteArray(0)))
    }

    @Test
    fun imageDecisionByContent() {
        val max = 10L
        assertEquals(ShareInput.ImageStep.PASS_PNG, ShareInput.imageStep(isPng = true, size = 10, maxBytes = max))
        assertEquals(ShareInput.ImageStep.TOO_LARGE, ShareInput.imageStep(isPng = true, size = 11, maxBytes = max))
        assertEquals(ShareInput.ImageStep.CONVERT, ShareInput.imageStep(isPng = false, size = 5, maxBytes = max))
        // 非 PNG 源文件已经超限：转出来的 PNG 只会更大，直接拒绝
        assertEquals(ShareInput.ImageStep.TOO_LARGE, ShareInput.imageStep(isPng = false, size = 11, maxBytes = max))
        // 大小未知
        assertEquals(ShareInput.ImageStep.CONVERT, ShareInput.imageStep(isPng = false, size = -1, maxBytes = max))
    }

    @Test
    fun sampleSizeKeepsPixelsUnderBudget() {
        assertEquals(1, ShareInput.sampleSize(1000, 1000))
        assertEquals(1, ShareInput.sampleSize(4000, 3000))
        // 12 MP 以内不缩，超过按 2 的幂缩
        assertEquals(2, ShareInput.sampleSize(8000, 6000))
        assertEquals(4, ShareInput.sampleSize(16000, 12000))
        assertNull(ShareInput.sampleSize(0, 100))
        assertNull(ShareInput.sampleSize(-1, -1))
        // 声明尺寸大到离谱：不解
        assertNull(ShareInput.sampleSize(200_000, 200_000))
    }
}
