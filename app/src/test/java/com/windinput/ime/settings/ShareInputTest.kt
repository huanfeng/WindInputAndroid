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

    private val pkg = "com.windinput.ime"

    @Test
    fun ownAuthorityDetection() {
        assertTrue(ShareInput.isOwnAuthority("com.windinput.ime.fileprovider", pkg))
        // 大小写、用户号前缀、userinfo 伪装、端口、结尾点都归一
        assertTrue(ShareInput.isOwnAuthority("COM.WindInput.IME.FileProvider", pkg))
        assertTrue(ShareInput.isOwnAuthority("10@com.windinput.ime.fileprovider", pkg))
        assertTrue(ShareInput.isOwnAuthority("evil@com.windinput.ime.fileprovider", pkg))
        assertTrue(ShareInput.isOwnAuthority("com.windinput.ime.fileprovider:80", pkg))
        assertTrue(ShareInput.isOwnAuthority("com.windinput.ime.fileprovider.", pkg))
        assertTrue(ShareInput.isOwnAuthority(" com.windinput.ime.fileprovider ", pkg))
    }

    @Test
    fun foreignAuthorityIsNotOwn() {
        assertFalse(ShareInput.isOwnAuthority("media", pkg))
        assertFalse(ShareInput.isOwnAuthority(null, pkg))
        assertFalse(ShareInput.isOwnAuthority("", pkg))
        // userinfo 里写自家名字，真正的 authority 是 @ 后面的
        assertFalse(ShareInput.isOwnAuthority("com.windinput.ime.fileprovider@evil.example", pkg))
        // 另一个应用（包名以本包名为前缀）
        assertFalse(ShareInput.isOwnAuthority("com.windinput.ime.dev.fileprovider", pkg))
    }

    @Test
    fun screenKeepsOnlyContentStreams() {
        val s = ShareInput.screen(
            listOf(
                ShareInput.StreamRef("content", "media"),
                ShareInput.StreamRef("file", null),
                ShareInput.StreamRef("http", "example.com"),
                ShareInput.StreamRef(null, null),
                ShareInput.StreamRef("CONTENT", "docs"),
            ),
            pkg,
        )
        assertNull(s.reject)
        assertEquals(listOf(0, 4), s.keep)
    }

    @Test
    fun screenRejectsOwnProviderWholesale() {
        val s = ShareInput.screen(
            listOf(ShareInput.StreamRef("content", "media"), ShareInput.StreamRef("content", "com.windinput.ime.fileprovider")),
            pkg,
        )
        assertEquals(ShareInput.Reject.UNSUPPORTED, s.reject)
    }

    @Test
    fun screenCapsStreamCount() {
        val ok = List(ShareInput.MAX_IMAGES) { ShareInput.StreamRef("content", "media") }
        assertNull(ShareInput.screen(ok, pkg).reject)
        val over = ok + ShareInput.StreamRef("content", "media")
        assertEquals(ShareInput.Reject.TOO_MANY, ShareInput.screen(over, pkg).reject)
        assertTrue(ShareInput.screen(over, pkg).keep.isEmpty())
    }

    @Test
    fun planRejectsTooManyImages() {
        val mimes = List(ShareInput.MAX_IMAGES + 1) { "image/png" }
        assertEquals(ShareInput.Plan.Reject(ShareInput.Reject.TOO_MANY), ShareInput.plan("image/*", null, mimes))
        assertEquals(ShareInput.Plan.Images(ShareInput.MAX_IMAGES), ShareInput.plan("image/*", null, mimes.dropLast(1)))
    }

    /** 取分享内容时任何一步抛异常（坏包裹、类型不符）都当没有可分享内容 */
    @Test
    fun readExtrasSwallowsBadParcel() {
        val (t, s) = ShareInput.readExtras<String>({ throw ClassCastException() }, { listOf("a") })
        assertNull(t)
        assertTrue(s.isEmpty())
        val (t2, s2) = ShareInput.readExtras<String>({ "hi" }, { throw IllegalStateException("bad parcel") })
        assertNull(t2)
        assertTrue(s2.isEmpty())
        val (t3, s3) = ShareInput.readExtras({ "hi" }, { listOf("a") })
        assertEquals("hi", t3)
        assertEquals(listOf("a"), s3)
    }

    /** PNG 直通也要在像素预算内，超了走转码缩小 */
    @Test
    fun pngPassThroughRespectsPixelBudget() {
        assertTrue(ShareInput.pngPassThrough(4000, 3000)) // 恰 1200 万
        assertFalse(ShareInput.pngPassThrough(4001, 3000))
        assertFalse(ShareInput.pngPassThrough(30000, 30000))
        assertFalse(ShareInput.pngPassThrough(0, 100))
    }

    /** 发送被拒后等会话与引擎就绪：就绪即重发，没就绪等到上限才放弃 */
    @Test
    fun retryDecisionWaitsThenGivesUp() {
        assertEquals(ShareInput.Retry.SEND, ShareInput.retryDecision(0, true))
        assertEquals(ShareInput.Retry.WAIT, ShareInput.retryDecision(0, false))
        assertEquals(ShareInput.Retry.WAIT, ShareInput.retryDecision(ShareInput.RETRY_WAIT_MS - 1, false))
        assertEquals(ShareInput.Retry.GIVE_UP, ShareInput.retryDecision(ShareInput.RETRY_WAIT_MS, false))
        // 恰在上限时就绪：仍发
        assertEquals(ShareInput.Retry.SEND, ShareInput.retryDecision(ShareInput.RETRY_WAIT_MS, true))
    }
}
