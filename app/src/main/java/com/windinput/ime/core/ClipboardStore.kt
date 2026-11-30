package com.windinput.ime.core

import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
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
        val text = clip.getItemAt(0)?.coerceToText(null)?.toString() ?: return
        if (text.isBlank() || text.length > MAX_TEXT_LEN) return
        add(text)
        onNewClip?.invoke(text)
        onCopied?.invoke(text, false)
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
