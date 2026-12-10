package com.windinput.ime.core

/**
 * 剪贴板历史的纯逻辑（不碰 Android，JVM 单测直接测）：本机复制与同步来的条目、去重、条数上限、哪些落盘。
 *
 * 同步来的条目（局域网剪贴板同步，见 [SyncHub]）只留在内存：剪贴板同步的内容不明文落盘。
 * 用户置顶即表示要留着，转为普通条目、随历史落盘。同步条目按 `id` 去重，同一条经不同路径再到也只收一次。
 *
 * 同步来的图片（[addImageFromSync]）只有缩略图与大小：原图在来源设备，点选后才去取。图片条目 `text` 为空、
 * 按 `syncId` 删除，不能置顶（置顶要落盘，而本机没有原图）。
 */
class ClipEntries(
    private val maxUnpinned: Int = 50,
    private val maxSyncIds: Int = 256,
) {

    data class Entry(
        val text: String,
        val time: Long,
        val pinned: Boolean,
        /** 来源设备名；本机复制为 null */
        val from: String? = null,
        /** 同步条目的 id；本机复制或已置顶转存的为 null */
        val syncId: String? = null,
        /** 图片原图字节数；文字为 null */
        val imageSize: Int? = null,
        /** 图片缩略图（PNG，只在内存） */
        val thumb: ByteArray? = null,
    ) {
        /** 写进历史文件：同步来的（未置顶）只在内存 */
        val persistent: Boolean get() = syncId == null
    }

    private val entries = mutableListOf<Entry>()

    /** 收过的同步 id（最近 [maxSyncIds] 个，按到达顺序） */
    private val seenIds = LinkedHashSet<String>()

    /**
     * 同步刚写进系统剪贴板、监听随后会报回来的正文（自动写入）：那一次不是本机复制，只留内存。
     * 写入在同步线程、报回在主线程，故单独加锁。
     */
    private val syncWrites = ArrayDeque<String>()

    @Synchronized
    fun expectSyncWrite(text: String) {
        syncWrites.addLast(text)
        while (syncWrites.size > 8) syncWrites.removeFirst()
    }

    @Synchronized
    fun consumeSyncWrite(text: String): Boolean = syncWrites.remove(text)

    /** 最新在前，置顶优先 */
    fun list(): List<Entry> =
        entries.sortedWith(compareByDescending<Entry> { it.pinned }.thenByDescending { it.time })

    /** 要落盘的条目 */
    fun persistable(): List<Entry> = entries.filter { it.persistent }

    /**
     * 本机剪贴板变了。同文重复只刷新时间（保留置顶态与来源）。是同步自己写进去的（[expectSyncWrite]）
     * 则按同步条目只留内存：隐私说明承诺收到的内容置顶前不进历史文件。
     */
    fun add(text: String, now: Long) {
        val fromSync = consumeSyncWrite(text)
        val i = entries.indexOfFirst { it.text == text && it.imageSize == null }
        if (i >= 0) {
            entries[i] = entries[i].copy(time = now)
        } else {
            entries += Entry(text, now, pinned = false, syncId = if (fromSync) WRITTEN_BY_SYNC else null)
            trim()
        }
    }

    /**
     * 同步来的一条。同 `id` 已收过返回 false、什么都不改；同文已在历史里则刷新时间并标上来源
     * （本机已有的条目仍照常落盘）。
     */
    fun addFromSync(text: String, fromName: String, id: String, now: Long): Boolean {
        if (id in seenIds) return false
        seenIds += id
        while (seenIds.size > maxSyncIds) seenIds.remove(seenIds.first())
        val i = entries.indexOfFirst { it.text == text && it.imageSize == null }
        if (i >= 0) {
            val e = entries[i]
            // 自动写入先报回来的那条：补上真正的 id，仍只在内存
            entries[i] = e.copy(time = now, from = fromName, syncId = if (e.syncId != null) id else null)
        } else {
            entries += Entry(text, now, pinned = false, from = fromName, syncId = id)
            trim()
        }
        return true
    }

    /** 同步来的一张图片的预告。同 `id` 已收过返回 false */
    fun addImageFromSync(id: String, fromName: String, size: Int, thumb: ByteArray, now: Long): Boolean {
        if (id in seenIds) return false
        seenIds += id
        while (seenIds.size > maxSyncIds) seenIds.remove(seenIds.first())
        entries += Entry("", now, pinned = false, from = fromName, syncId = id, imageSize = size, thumb = thumb)
        trim()
        return true
    }

    /** 按同步 id 删一条（图片条目用） */
    fun removeSync(id: String): Boolean = entries.removeAll { it.syncId == id }

    /** 置顶 / 取消置顶；置顶的同步条目转为普通条目（随历史落盘）。返回是否有变化 */
    fun setPinned(text: String, pinned: Boolean): Boolean {
        val i = entries.indexOfFirst { it.text == text && it.imageSize == null }
        if (i < 0) return false
        entries[i] = entries[i].copy(pinned = pinned, syncId = if (pinned) null else entries[i].syncId)
        return true
    }

    fun remove(text: String): Boolean = entries.removeAll { it.text == text && it.imageSize == null }

    /** 清空（保留置顶项） */
    fun clearUnpinned(): Boolean = entries.removeAll { !it.pinned }

    /** 关掉同步剪贴板：同步来的（未置顶，只在内存的）条目一并清掉，与桌面一致 */
    fun clearSync(): Boolean = entries.removeAll { it.syncId != null && !it.pinned }

    /** 读盘结果并入：已在内存里的同文条目为准 */
    fun merge(fromDisk: List<Entry>) {
        val known = entries.filter { it.imageSize == null }.mapTo(HashSet()) { it.text }
        entries += fromDisk.filter { it.text !in known }
        trim()
    }

    private fun trim() {
        val unpinned = entries.filter { !it.pinned }.sortedByDescending { it.time }
        if (unpinned.size <= maxUnpinned) return
        val evict = unpinned.drop(maxUnpinned).toSet()
        entries.removeAll { it in evict }
    }

    companion object {
        /** 同步写进剪贴板、还没对上 id 的条目的占位 id（只为标「只在内存」） */
        const val WRITTEN_BY_SYNC = ""

        /** 剪贴板描述是文字（`text/` 开头，`text/uri-list` 除外）：只有这种才当文字发给别的设备 */
        fun isText(mimeTypes: List<String>): Boolean =
            mimeTypes.any { it.startsWith("text/") && it != "text/uri-list" }

        /**
         * 剪贴板描述里的「敏感内容」标记（密码管理器等）。键名是 API 33 的 `ClipDescription.EXTRA_IS_SENSITIVE`；
         * 更早的系统上不少密码管理器也写同一个键，所以不按系统版本判断。
         */
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

        /** 读得出敏感标记：键存在且为 true（个别应用写成字符串 "true"） */
        fun isSensitive(get: (String) -> Any?): Boolean = when (val v = get(EXTRA_IS_SENSITIVE)) {
            is Boolean -> v
            is String -> v.equals("true", ignoreCase = true)
            else -> false
        }
    }
}
