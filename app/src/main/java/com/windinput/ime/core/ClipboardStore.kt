package com.windinput.ime.core

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

/**
 * 剪贴板历史存储：监听系统剪贴板，JSON 持久化（设备本地，不进 user 同步树）。
 *
 * 能力对齐 fcitx5 ClipboardManager 的核心子集：置顶、删除、清空(跳过置顶)、
 * 条数上限、敏感内容跳过(IS_SENSITIVE 标记)。条目逻辑在 [ClipEntries]。
 * 过渡实现：数据量小（上限 50 条），全量读写 JSON 文件；后续量大再换 SQLite。
 *
 * 局域网剪贴板同步：本机复制经 [onCopied] 交给同步（敏感内容只报「有一次敏感复制」，不带正文）；
 * 同步来的条目经 [addFromSync] 进历史，标来源设备、按 id 去重、只在内存（置顶后才落盘）。
 * 图片：开了「同步图片」（[imagesOn]）时，首项是 `image/` URI 的复制在 IO 线程读出（≤ 10 MB，非 PNG 转 PNG）
 * 交给 [onImageCopied]；同步来的图片经 [addImageFromSync] 只以缩略图进历史（内存）。
 *
 * 读写盘都在单独的 IO 线程：单条最长 10 万字、50 条就是几 MB，此前在输入法服务 onCreate
 * 和每次复制时都在主线程上整份读写（StrictMode 记到）。列表本身只在主线程上改。
 */
class ClipboardStore(context: Context) : ClipboardManager.OnPrimaryClipChangedListener {

    private companion object {
        const val TAG = "ClipboardStore"
        const val MAX_TEXT_LEN = 100_000
    }

    private val file = File(context.filesDir, "clipboard.json")
    private val resolver = context.applicationContext.contentResolver
    private val clipboardManager =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private val entries = ClipEntries()
    private val io = Executors.newSingleThreadExecutor { Thread(it, "clipboard-io") }
    private val main = Handler(Looper.getMainLooper())

    /** 盘上的历史读进来之前不写盘：那时写下去的只有新复制的几条，会盖掉旧历史 */
    private var loaded = false
    private var dirtyBeforeLoad = false

    /** 历史变化通知（面板刷新用） */
    var onChanged: (() -> Unit)? = null

    /** 新复制内容通知（候选条"粘贴建议"用，与 onChanged 独立） */
    var onNewClip: ((String) -> Unit)? = null

    /**
     * 每次本机复制都报给剪贴板同步：`(text, sensitive)`。敏感内容（密码管理器）报 `("", true)`，
     * 正文不出这个类；同步据此只更新防回弹状态、不发送。
     */
    var onCopied: ((String, Boolean) -> Unit)? = null

    /** 「同步图片」开着没有（每次复制图片时问一次） */
    var imagesOn: () -> Boolean = { false }

    /** 单张图片上限（MB，随设置）；读剪贴板图片时取一次 */
    var imageMaxMb: () -> Int = { com.windinput.ime.settings.SyncModel.CLIP_IMAGE_DEFAULT_MB }

    /** 本机复制了图片（PNG，IO 线程上调用） */
    var onImageCopied: ((ByteArray) -> Unit)? = null

    /** 图片没发出去的提示（主线程） */
    var onImageNotice: ((String) -> Unit)? = null

    init {
        io.execute {
            val fromDisk = readFile()
            main.post { merge(fromDisk) }
        }
    }

    fun start() = clipboardManager.addPrimaryClipChangedListener(this)

    /** 服务销毁时调：排队中的写盘做完再退出 IO 线程 */
    fun stop() {
        clipboardManager.removePrimaryClipChangedListener(this)
        io.shutdown()
    }

    /** 最新在前，置顶优先 */
    fun list(): List<ClipEntries.Entry> = entries.list()

    override fun onPrimaryClipChanged() {
        val clip = clipboardManager.primaryClip ?: return
        // 敏感内容（密码管理器等）不入历史、不同步。键名同 API 33 的 EXTRA_IS_SENSITIVE，更早的系统上也有应用写
        if (clip.description?.extras?.let { ex -> ClipEntries.isSensitive { @Suppress("DEPRECATION") ex.get(it) } } == true) {
            onCopied?.invoke("", true)
            return
        }
        val item = clip.getItemAt(0)
        val desc = clip.description
        val mimes = desc?.let { d -> (0 until d.mimeTypeCount).map { d.getMimeType(it) } }.orEmpty()
        val uri = item?.uri
        if (uri != null && mimes.any { it.startsWith("image/") }) {
            // 图片不进文字历史（coerceToText 只会得到一串 content:// 地址）
            readImage(uri, mimes)
            return
        }
        val text = item?.coerceToText(null)?.toString() ?: return
        if (text.isBlank() || text.length > MAX_TEXT_LEN) return
        add(text)
        onNewClip?.invoke(text)
        // 不是文字（文件、意图等，coerceToText 得到的是 content:// 地址）：不发，只让同步作废防回弹记忆
        if (ClipEntries.isText(mimes)) onCopied?.invoke(text, false) else onCopied?.invoke("", true)
    }

    /**
     * 同步即将把这段正文写进系统剪贴板（自动写入，任意线程）：监听报回的那一次按同步条目只留内存，
     * 不进历史文件；仍照常报给同步，好让它认出是回弹。
     */
    fun expectSyncWrite(text: String) = entries.expectSyncWrite(text)

    /** 关掉同步剪贴板：同步来的条目清掉（主线程） */
    fun clearSync() {
        if (entries.clearSync()) persistAndNotify()
    }

    fun add(text: String) {
        entries.add(text, System.currentTimeMillis())
        persistAndNotify()
    }

    /** 同步来的一条（主线程调用）：标来源设备、按 id 去重。返回是否新收 */
    fun addFromSync(text: String, fromName: String, id: String): Boolean {
        if (!entries.addFromSync(text, fromName, id, System.currentTimeMillis())) return false
        persistAndNotify()
        return true
    }

    /** 同步来的图片预告（主线程）：只有缩略图。返回是否新收 */
    fun addImageFromSync(id: String, fromName: String, size: Int, thumb: ByteArray): Boolean {
        if (!entries.addImageFromSync(id, fromName, size, thumb, System.currentTimeMillis())) return false
        persistAndNotify()
        return true
    }

    fun removeSync(id: String) {
        if (entries.removeSync(id)) persistAndNotify()
    }

    /** 复制的图片：按开关与类型决定读不读，读出后交给同步（不进历史、不落盘） */
    private fun readImage(uri: Uri, mimes: List<String>) {
        if (io.isShutdown) return
        val on = imagesOn()
        val maxMb = imageMaxMb()
        val maxBytes = ClipImages.maxBytes(maxMb)
        io.execute {
            val size = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }
                .getOrNull() ?: -1L
            val read = when (ClipImages.readDecision(on, mimes, size, maxBytes)) {
                ClipImages.Read.SKIP -> {
                    // 剪贴板已换成别的东西：让同步作废防回弹记忆，但不发
                    main.post { onCopied?.invoke("", true) }
                    return@execute
                }
                ClipImages.Read.TOO_LARGE -> ClipImages.ImageRead.TooLarge
                ClipImages.Read.PNG -> readCapped(uri, maxBytes)
                ClipImages.Read.CONVERT -> when (val raw = readCapped(uri, maxBytes)) {
                    is ClipImages.ImageRead.Ok ->
                        toPng(raw.png)?.let { ClipImages.ImageRead.Ok(it) } ?: ClipImages.ImageRead.Failed
                    else -> raw
                }
            }
            val notice = ClipImages.readNotice(read, maxMb)
            if (notice != null || read !is ClipImages.ImageRead.Ok) {
                main.post { onImageNotice?.invoke(notice ?: ClipImages.READ_FAILED) }
                return@execute
            }
            onImageCopied?.invoke(read.png)
        }
    }

    /** 读至多上限 + 1 字节：超过上限是 TooLarge，打不开 / 读不了是 Failed */
    private fun readCapped(uri: Uri, maxBytes: Long): ClipImages.ImageRead = try {
        resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return ClipImages.ImageRead.TooLarge
                out.write(buf, 0, n)
            }
            ClipImages.ImageRead.Ok(out.toByteArray())
        } ?: ClipImages.ImageRead.Failed
    } catch (e: Exception) {
        Log.w(TAG, "read clipboard image failed", e)
        ClipImages.ImageRead.Failed
    }

    private fun toPng(bytes: ByteArray): ByteArray? = try {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            .also { bmp.recycle() }
    } catch (e: Throwable) {
        // 位图太大解不开（OOM）等：不发
        Log.w(TAG, "convert clipboard image failed", e)
        null
    }

    fun setPinned(text: String, pinned: Boolean) {
        if (entries.setPinned(text, pinned)) persistAndNotify()
    }

    fun remove(text: String) {
        if (entries.remove(text)) persistAndNotify()
    }

    /** 清空（保留置顶项） */
    fun clearUnpinned() {
        if (entries.clearUnpinned()) persistAndNotify()
    }

    private fun persistAndNotify() {
        if (loaded) {
            val snapshot = entries.persistable()
            if (!io.isShutdown) io.execute { writeFile(snapshot) }
        } else {
            dirtyBeforeLoad = true
        }
        onChanged?.invoke()
    }

    /** 读盘结果并进内存（主线程）：读完之前已复制的条目保留，同文以内存里的为准 */
    private fun merge(fromDisk: List<ClipEntries.Entry>) {
        entries.merge(fromDisk)
        loaded = true
        if (dirtyBeforeLoad) persistAndNotify() else onChanged?.invoke()
    }

    private fun writeFile(snapshot: List<ClipEntries.Entry>) {
        try {
            val arr = JSONArray()
            for (e in snapshot) {
                arr.put(
                    JSONObject()
                        .put("text", e.text)
                        .put("time", e.time)
                        .put("pinned", e.pinned),
                )
            }
            // 先写临时文件再改名：写到一半被杀不会留下半截 JSON（那样整份历史都读不回来）
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(file)) Log.w(TAG, "replace clipboard.json failed")
        } catch (e: Exception) {
            Log.w(TAG, "persist clipboard failed", e)
        }
    }

    private fun readFile(): List<ClipEntries.Entry> {
        if (!file.isFile) return emptyList()
        return try {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ClipEntries.Entry(o.getString("text"), o.getLong("time"), o.getBoolean("pinned"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "load clipboard failed", e)
            emptyList()
        }
    }
}
