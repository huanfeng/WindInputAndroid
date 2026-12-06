package com.windinput.ime.settings

/**
 * 「发送到」分享入口的纯判定（不碰 Android，JVM 单测直接测）：分享来的是文本还是图片、文本能不能发、
 * 图片原样发还是转 PNG、解码时缩多少。上限与核心一致：文本 16 KB（UTF-8 字节），图片随设置的 `image_max_mb`。
 */
object ShareInput {

    /** 核心单条文本上限（字节，与引擎 `MAX_TEXT` 一致；超了核心也会拒） */
    const val MAX_TEXT_BYTES = 16 * 1024

    /** 解码后像素上限（ARGB 约 48 MB），超了按 2 的幂缩小采样 */
    const val MAX_DECODE_PIXELS = 12_000_000L

    /** 声明单边超过此值直接不解（畸形文件可声明巨大尺寸） */
    const val REJECT_SIDE = 65_536

    enum class Kind { TEXT, IMAGE, OTHER }

    /** 一次最多发多少张图片（超出整体拒绝） */
    const val MAX_IMAGES = 20

    enum class Reject { EMPTY, TEXT_TOO_LONG, UNSUPPORTED, TOO_MANY }

    /** 分享来的一个流 URI 的出处（只取判定要用的两段） */
    data class StreamRef(val scheme: String?, val authority: String?)

    /** [screen] 的结果：`keep` 是留下的下标；`reject` 非空时整体拒绝 */
    data class Screen(val keep: List<Int>, val reject: Reject?)

    /** 本应用自家 FileProvider 的 authority（`applicationId` + `.fileprovider`） */
    private fun ownFileProviderAuthority(pkg: String) = "${pkg.lowercase()}.fileprovider"

    /**
     * authority 是不是本应用自家的 FileProvider。系统解析 authority 时取最后一个 `@` 之后的部分
     * （前面是用户号 / userinfo），大小写不敏感地归一，并去掉端口与结尾点，免得伪装写法绕过。
     * 本包以外的 provider 由调用方再用 `resolveContentProvider` 核一遍。
     */
    fun isOwnAuthority(authority: String?, ownPackage: String): Boolean {
        if (authority.isNullOrBlank()) return false
        val host = authority.trim().substringAfterLast('@').substringBefore(':').trim().trimEnd('.').lowercase()
        return host == ownFileProviderAuthority(ownPackage)
    }

    /**
     * 过滤分享来的流：数量超限整体拒绝；只留 content://；任一条指向本应用自家 provider 整体拒绝
     * （否则导出的分享页会替别的应用读本应用私有文件）。
     */
    fun screen(refs: List<StreamRef>, ownPackage: String): Screen {
        if (refs.size > MAX_IMAGES) return Screen(emptyList(), Reject.TOO_MANY)
        val keep = ArrayList<Int>()
        refs.forEachIndexed { i, r ->
            if (r.scheme.equals("content", ignoreCase = true)) {
                if (isOwnAuthority(r.authority, ownPackage)) return Screen(emptyList(), Reject.UNSUPPORTED)
                keep += i
            }
        }
        return Screen(keep, null)
    }

    sealed class Plan {
        data class Text(val text: String) : Plan()
        data class Images(val count: Int) : Plan()
        /** 任意文件逐个原样发（开关 any-file） */
        data class Files(val count: Int) : Plan()
        data class Reject(val reason: ShareInput.Reject) : Plan()
    }

    /** 逐张图片的处理决定：PASS 原样发，CONVERT 解码转 PNG */
    enum class ImageStep { PASS, CONVERT, TOO_LARGE }

    fun kindOf(mime: String?): Kind {
        val m = mime?.substringBefore(';')?.trim()?.lowercase() ?: return Kind.OTHER
        return when {
            m.startsWith("image/") -> Kind.IMAGE
            m == "text/plain" -> Kind.TEXT
            else -> Kind.OTHER
        }
    }

    /**
     * 由意图的 MIME、`EXTRA_TEXT` 与各 `EXTRA_STREAM` 的类型（取不到为 null）定本次要发什么。
     * 图片优先于文本（图片分享常附带标题 / 链接文字）；流里有明确的非图片类型就整体拒绝。
     * `anyFile`（开关 any-file）：有流且不全是图片时按文件原样发；全是图片仍走图片（认得的原样发，其余转 PNG）。
     */
    fun plan(mime: String?, text: String?, streamMimes: List<String?>, anyFile: Boolean = false): Plan {
        if (anyFile && streamMimes.isNotEmpty()) {
            if (streamMimes.size > MAX_IMAGES) return Plan.Reject(Reject.TOO_MANY)
            val allImages = kindOf(mime) == Kind.IMAGE && streamMimes.all { it == null || kindOf(it) == Kind.IMAGE }
            if (!allImages) return Plan.Files(streamMimes.size)
        }
        return when (kindOf(mime)) {
            Kind.TEXT -> textPlan(text)
            Kind.IMAGE -> {
                if (streamMimes.isEmpty()) return Plan.Reject(Reject.EMPTY)
                if (streamMimes.size > MAX_IMAGES) return Plan.Reject(Reject.TOO_MANY)
                if (streamMimes.any { it != null && kindOf(it) != Kind.IMAGE }) return Plan.Reject(Reject.UNSUPPORTED)
                Plan.Images(streamMimes.size)
            }
            Kind.OTHER -> Plan.Reject(Reject.UNSUPPORTED)
        }
    }

    private fun textPlan(text: String?): Plan {
        if (text.isNullOrBlank()) return Plan.Reject(Reject.EMPTY)
        if (text.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) return Plan.Reject(Reject.TEXT_TOO_LONG)
        return Plan.Text(text)
    }

    /** 按魔数认对端能直接收的格式（与核心 `sniff_image_mime` 一致）：PNG / JPEG / GIF / WebP / BMP，其余 null */
    fun sniffImageMime(head: ByteArray): String? {
        fun at(i: Int, vararg b: Int) = head.size >= i + b.size && b.indices.all { head[i + it] == b[it].toByte() }
        return when {
            at(0, 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png"
            at(0, 0xFF, 0xD8, 0xFF) -> "image/jpeg"
            at(0, 0x47, 0x49, 0x46, 0x38, 0x37, 0x61) || at(0, 0x47, 0x49, 0x46, 0x38, 0x39, 0x61) -> "image/gif"
            at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50) -> "image/webp"
            at(0, 0x42, 0x4D) -> "image/bmp"
            else -> null
        }
    }

    /**
     * 读到图片字节后：认得的格式（[sniffImageMime]）原样发，其余（HEIC 等）解码转 PNG；超限拒绝。`size` 未知传 -1。
     * 要转码的源文件本身已超限时，转出来的 PNG 只会更大，同样拒绝。
     */
    fun imageStep(mime: String?, size: Long, maxBytes: Long): ImageStep = when {
        size > maxBytes -> ImageStep.TOO_LARGE
        mime != null -> ImageStep.PASS
        else -> ImageStep.CONVERT
    }

    // ── 任意文件（开关 any-file） ──

    /** 单个文件的上限（与核心 `MAX_FILE` 一致：2 GiB） */
    const val MAX_FILE_BYTES = 2L shl 30

    /** 设置里的单文件上限（MB）换成字节，封顶 [MAX_FILE_BYTES] */
    fun maxFileBytes(mb: Int): Long = minOf(mb.coerceAtLeast(1).toLong() shl 20, MAX_FILE_BYTES)

    /** 发出去用的文件名：提供方给的显示名，没有就用 URI 最后一段，再没有叫 file（核心还会再清洗） */
    fun fileName(display: String?, lastSegment: String?): String =
        display?.trim()?.takeIf { it.isNotEmpty() }
            ?: lastSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: "file"

    /** 文件大小：普通文件以描述符的实际长度为准；不是（管道等）就只能信提供方的 SIZE 列；都没有为 -1 */
    fun fileSize(column: Long?, fstat: Long?, regular: Boolean): Long = when {
        regular && fstat != null && fstat >= 0 -> fstat
        column != null && column >= 0 -> column
        else -> -1L
    }

    /** 一个文件怎么交给核心：普通文件直接交描述符；管道之类先拷成私有临时文件（核心要随机读）；超限拒绝 */
    enum class FileStep { DIRECT, COPY, TOO_LARGE }

    fun fileStep(regular: Boolean, size: Long, maxBytes: Long): FileStep = when {
        size > maxBytes -> FileStep.TOO_LARGE
        regular -> FileStep.DIRECT
        else -> FileStep.COPY
    }

    sealed class Copied {
        data class Ok(val bytes: Long) : Copied()
        data object TooLarge : Copied()
        data object Cancelled : Copied()
    }

    /** 流式拷贝，最多 `max` 字节（多一个字节即超限，不往下读）；每块之间查 `cancelled` */
    fun copyCapped(ins: java.io.InputStream, out: java.io.OutputStream, max: Long, cancelled: () -> Boolean = { false }): Copied {
        val buf = ByteArray(256 * 1024)
        var total = 0L
        while (true) {
            if (cancelled()) return Copied.Cancelled
            val n = ins.read(buf)
            if (n < 0) return Copied.Ok(total)
            total += n
            if (total > max) return Copied.TooLarge
            out.write(buf, 0, n)
        }
    }

    enum class Retry { SEND, WAIT, GIVE_UP }

    /** 发送被拒（会话不在 / 引擎还没起）后等就绪的最长时间与查询间隔 */
    const val RETRY_WAIT_MS = 5_000L
    const val RETRY_POLL_MS = 200L

    /** 已等 `elapsedMs`、此刻会话与引擎就绪与否：就绪即重发；没就绪等到上限才放弃 */
    fun retryDecision(elapsedMs: Long, ready: Boolean): Retry = when {
        ready -> Retry.SEND
        elapsedMs >= RETRY_WAIT_MS -> Retry.GIVE_UP
        else -> Retry.WAIT
    }

    /** 能否原样直通：像素数在解码预算内（超了走转码缩小，对端才解得动） */
    fun passThrough(w: Int, h: Int): Boolean =
        w > 0 && h > 0 && w.toLong() * h <= MAX_DECODE_PIXELS

    /** 取分享内容（文字与流）：任何一步抛异常（坏包裹、类型不符）都当没有可分享内容 */
    fun <T> readExtras(text: () -> CharSequence?, streams: () -> List<T>): Pair<String?, List<T>> = try {
        val t = text()?.toString()
        t to streams()
    } catch (e: Exception) {
        null to emptyList()
    }

    /** 按只读出的尺寸定 `inSampleSize`（2 的幂，使像素数不超预算）；尺寸不可信返回 null（不解码） */
    fun sampleSize(w: Int, h: Int): Int? {
        if (w <= 0 || h <= 0 || w > REJECT_SIDE || h > REJECT_SIDE) return null
        var s = 1
        while ((w.toLong() / s) * (h.toLong() / s) > MAX_DECODE_PIXELS) s *= 2
        return s
    }
}
