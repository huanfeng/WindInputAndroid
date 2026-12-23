package com.windinput.ime.core

/**
 * 剪贴板图片同步的纯判定（不碰 Android，JVM 单测直接测）：读不读、要不要转 PNG、能不能直接插进输入框、显示文案。
 * 单张上限随设置（`clip.image_max_mb`，1–200 MB，出厂 50；设计 docs/design/sync-clipboard.md §7，主仓）。
 */
object ClipImages {

    /** 单张上限（字节） */
    fun maxBytes(mb: Int): Long = mb.toLong() * 1024 * 1024

    enum class Read { SKIP, PNG, CONVERT, TOO_LARGE }

    /**
     * 本机剪贴板变了、首项是 URI 时：图片同步关着或不是图片不读；PNG 原样读，其余图片解码后转 PNG；
     * 已知大小超过上限不读、提示一次。`size` 取不到传 -1（读时再按上限截）。
     */
    fun readDecision(imagesOn: Boolean, mimeTypes: List<String>, size: Long, maxBytes: Long): Read {
        if (!imagesOn) return Read.SKIP
        val image = mimeTypes.firstOrNull { it.startsWith("image/") } ?: return Read.SKIP
        if (size > maxBytes) return Read.TOO_LARGE
        return if (image == "image/png") Read.PNG else Read.CONVERT
    }

    /**
     * 输入框标识：`session` 在每次换输入框（onStartInput，非 restarting）时加一，加上包名与 fieldId。
     * 点选图片时记下，取回（可能几十秒后）时再比：不同就不插进去，免得插进用户已切换到的别的应用。
     */
    data class EditorToken(val session: Long, val pkg: String?, val fieldId: Int)

    fun sameEditor(tapped: EditorToken?, now: EditorToken?): Boolean = tapped != null && tapped == now

    /** 缩略图最大边上限：超过就按 2 的幂缩小解码 */
    const val THUMB_MAX_SIDE = 1024

    /** 缩略图尺寸大于此直接不解（对端发来的，16 KB 的 PNG 也能声明巨大尺寸） */
    const val THUMB_REJECT_SIDE = 4096

    /** 按只读出的尺寸定解码缩放（BitmapFactory.Options.inSampleSize）；null = 不解 */
    fun thumbSampleSize(w: Int, h: Int): Int? {
        if (w <= 0 || h <= 0) return null
        val side = maxOf(w, h)
        if (side > THUMB_REJECT_SIDE) return null
        var s = 1
        while (side / s > THUMB_MAX_SIDE) s *= 2
        return s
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

    /** 收到图片的提示；null = 不提示。图片从不自动写入，完整提示总是指向剪贴板面板 */
    internal fun receivedToast(from: String, notify: com.windinput.ime.settings.SyncModel.ClipNotify): String? {
        val head = "收到来自 ${from.ifBlank { "其他设备" }} 的图片"
        return when (notify) {
            com.windinput.ime.settings.SyncModel.ClipNotify.OFF -> null
            com.windinput.ime.settings.SyncModel.ClipNotify.BRIEF -> head
            com.windinput.ime.settings.SyncModel.ClipNotify.FULL -> "$head，可在剪贴板面板取用"
        }
    }

    /** 键盘内提示行用的短文案；[count] 为合并的张数。关闭提示的不会走到这里 */
    internal fun receivedLine(from: String, notify: com.windinput.ime.settings.SyncModel.ClipNotify, count: Int): String {
        val head = if (count > 1) "收到 $count 张图片" else "收到图片"
        val tail = if (notify == com.windinput.ime.settings.SyncModel.ClipNotify.FULL) " · 在剪贴板面板" else ""
        return "$head · ${from.ifBlank { "其他设备" }}$tail"
    }

    /** 读本机剪贴板图片的结果：读到了、超过上限、内存不够、读不了（权限被拒、来源已失效、解码失败）。 */
    sealed interface ImageRead {
        class Ok(val png: ByteArray) : ImageRead
        object TooLarge : ImageRead
        object TooBig : ImageRead
        object Failed : ImageRead
    }

    /** 预分配好的缓冲恰好写满时直接交出，不再复制一份 */
    private class Exact(n: Int) : java.io.ByteArrayOutputStream(n) {
        fun bytes(): ByteArray = if (count == buf.size) buf else toByteArray()
    }

    /**
     * 读满 [input]，至多 [maxBytes]：超过即 [ImageRead.TooLarge]。已知大小（[size] ≥ 0）超限时一个字节都不读；
     * 已知大小时按它预分配，读完恰好写满就不再复制（50 MB 的图堆上只有一份）。
     * 内存不够（[OutOfMemoryError]）报 [ImageRead.TooBig]，不让 IO 线程把输入法进程带崩。
     */
    fun readAll(input: java.io.InputStream, size: Long, maxBytes: Long): ImageRead {
        if (size > maxBytes) return ImageRead.TooLarge
        return try {
            val out = Exact(if (size > 0) size.toInt() else 64 * 1024)
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return ImageRead.TooLarge
                out.write(buf, 0, n)
            }
            ImageRead.Ok(out.bytes())
        } catch (e: OutOfMemoryError) {
            ImageRead.TooBig
        }
    }

    /** 读图结果要给的提示；null 表示照常发出。只有真超限才说超限 */
    fun readNotice(r: ImageRead, maxMb: Int): String? = when (r) {
        is ImageRead.Ok -> if (r.png.size > maxBytes(maxMb)) tooLarge(maxMb) else null
        ImageRead.TooLarge -> tooLarge(maxMb)
        ImageRead.TooBig -> OUT_OF_MEMORY
        ImageRead.Failed -> READ_FAILED
    }

    /**
     * 取回的图片在 cacheDir 里是明文（commitContent 与剪贴板 URI 要能读），所以留得越短越好：
     * 至多 [KEEP_IMAGES] 张、至多 [MAX_KEEP_MS]。下一次取图前、键盘收起、进程启动时按 `keep = 0` 全清。
     * `files` 是 (文件名, 写入时刻 ms)；回要删的文件名。
     */
    fun expiredImages(files: List<Pair<String, Long>>, now: Long, keep: Int): List<String> {
        val newestFirst = files.sortedByDescending { it.second }
        return newestFirst.filterIndexed { i, (_, at) -> i >= keep || now - at >= MAX_KEEP_MS }.map { it.first }
    }

    const val KEEP_IMAGES = 1
    const val MAX_KEEP_MS = 2 * 60 * 1000L

    fun tooLarge(mb: Int): String = "图片超过 $mb MB，未同步"
    const val READ_FAILED = "读取图片失败"
    const val OUT_OF_MEMORY = "图片过大，内存不够，未同步"
    const val FETCHING = "正在取图片…"
    const val COMMITTED = "图片已插入"
    const val ON_CLIPBOARD = "图片已复制，长按输入框粘贴"
}
