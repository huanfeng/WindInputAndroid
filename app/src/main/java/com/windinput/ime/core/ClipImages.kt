package com.windinput.ime.core

/**
 * 剪贴板图片同步的纯判定（不碰 Android，JVM 单测直接测）：读不读、要不要转 PNG、能不能直接插进输入框、显示文案。
 * 上限与桌面一致：单张 10 MB（设计 docs/design/sync-clipboard.md §7，主仓）。
 */
object ClipImages {

    const val MAX_BYTES = 10 * 1024 * 1024

    enum class Read { SKIP, PNG, CONVERT, TOO_LARGE }

    /**
     * 本机剪贴板变了、首项是 URI 时：图片同步关着或不是图片不读；PNG 原样读，其余图片解码后转 PNG；
     * 已知大小超过上限不读、提示一次。`size` 取不到传 -1（读时再按上限截）。
     */
    fun readDecision(imagesOn: Boolean, mimeTypes: List<String>, size: Long): Read {
        if (!imagesOn) return Read.SKIP
        val image = mimeTypes.firstOrNull { it.startsWith("image/") } ?: return Read.SKIP
        if (size > MAX_BYTES) return Read.TOO_LARGE
        return if (image == "image/png") Read.PNG else Read.CONVERT
    }

    /** 目标输入框声明的可接收类型里有没有 PNG（`commitContent` 能不能用） */
    fun editorAcceptsPng(mimeTypes: Array<String>?): Boolean =
        mimeTypes.orEmpty().any { it == "image/png" || it == "image/*" || it == "*/*" }

    fun label(from: String, size: Int): String = "[图片] 来自 ${from.ifBlank { "其他设备" }}（${humanSize(size)}）"

    fun humanSize(n: Int): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> "%.0f KB".format(n / 1024.0)
        else -> "%.1f MB".format(n / 1024.0 / 1024.0)
    }

    fun receivedToast(from: String): String = "收到来自 ${from.ifBlank { "其他设备" }} 的图片，可在剪贴板面板取用"

    const val TOO_LARGE = "图片超过 10 MB，未同步"
    const val COMMITTED = "图片已插入"
    const val ON_CLIPBOARD = "图片已放入剪贴板，长按输入框粘贴"
}
