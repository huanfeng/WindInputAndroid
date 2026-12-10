package com.windinput.ime.core

/**
 * 互传任意文件的列表（纯逻辑，主线程上用；接线见 [SyncHub]）：由核心报来的待确认、进度、状态拼出，
 * 接收页、分享页、前台服务都看它。时间一律用 unix 毫秒（`expiresAtMs` 是核心给的 unix 毫秒）。
 *
 * 核心正常时每份都会报结局；它没报（同步线程异常退出等）时由 [sweep] 兜底收掉，免得引擎与前台服务一直被占着。
 */
class TransferBoard(
    private val maxItems: Int = MAX_ITEMS,
    private val keepEndedMs: Long = KEEP_ENDED_MS,
    private val staleActiveMs: Long = STALE_ACTIVE_MS,
    private val staleOutgoingMs: Long = STALE_OUTGOING_MS,
) {

    /** 与核心 `TRANSFER_STATE_*` 同序 */
    enum class State {
        PENDING, ACTIVE, DONE, REJECTED, CANCELLED, FAILED;

        val live: Boolean get() = this == PENDING || this == ACTIVE

        companion object {
            fun of(code: Int): State? = entries.getOrNull(code)
        }
    }

    data class Item(
        val id: String,
        val name: String,
        val size: Long,
        /** 对端设备名 */
        val peer: String,
        /** 本机发出 */
        val outgoing: Boolean,
        val state: State,
        val reason: String = "",
        val done: Long = 0,
        /** 待确认的作废时刻（unix 毫秒）；不是待确认为 0 */
        val expiresAtMs: Long = 0,
        val risky: Boolean = false,
        /** 最近一次有消息的时刻 */
        val touchedAt: Long = 0,
        /** 进入结局的时刻；没结束为 0 */
        val endedAt: Long = 0,
        /** 收妥后转存到下载目录的文件 URI（转存成功才有）与类型 */
        val openUri: String = "",
        val openMime: String = "",
    ) {
        /** 等本机用户确认（只有收的方向会有） */
        val awaitingUser: Boolean get() = state == State.PENDING && !outgoing
    }

    /** 先来的在前（第一次见到的顺序，后续更新不挪位置） */
    private val list = ArrayList<Item>()
    /** 比登记先到的进度（发出的回执还没回来、对方已开始取）：id → (已传, 总数)，登记时补上 */
    private val early = LinkedHashMap<String, Pair<Long, Long>>()

    /** 最新在前 */
    fun items(): List<Item> = list.asReversed().toList()

    fun get(id: String): Item? = list.firstOrNull { it.id == id }

    /** 转存成功后记下可打开的 URI；认不得的 id 忽略 */
    fun setOpen(id: String, uri: String, mime: String): Boolean {
        val old = get(id) ?: return false
        put(old.copy(openUri = uri, openMime = mime))
        return true
    }

    /** 有已结束的（可清空） */
    fun hasEnded(): Boolean = list.any { !it.state.live }

    /** 清空已结束的记录，进行中与待确认的保留；返回清掉几条 */
    fun clearEnded(): Int {
        val n = list.count { !it.state.live }
        list.removeAll { !it.state.live }
        return n
    }

    /** 等本机确认的，按到达先后 */
    fun awaiting(): List<Item> = list.filter { it.awaitingUser }

    /** 正在传的份数（两个方向） */
    fun activeCount(): Int = list.count { it.state == State.ACTIVE }

    /** 还有没结束的（待确认或进行中）：引擎得一直开着 */
    fun holdsEngine(): Boolean = list.any { it.state.live }

    /** 正在传的合计 (已传, 总数)，前台服务的进度条用 */
    fun activeProgress(): Pair<Long, Long> = list.filter { it.state == State.ACTIVE }
        .fold(0L to 0L) { (d, t), i -> (d + i.done) to (t + i.size) }

    /** 对方要发来一份，等本机确认。同一 id 重复报来时只更新 */
    fun onPending(id: String, from: String, name: String, size: Long, expiresAtMs: Long, risky: Boolean, now: Long): Boolean {
        val old = get(id)
        if (old != null && !old.state.live) return false
        put(Item(id, name, size, from, false, State.PENDING, expiresAtMs = expiresAtMs, risky = risky, touchedAt = now))
        return true
    }

    /** 本机发出了一份（核心收到回执）：对方取数前核心不报状态，先记一条待对方处理的 */
    fun onSent(id: String, name: String, size: Long, peer: String, now: Long) {
        if (get(id) != null) return
        put(Item(id, name, size, peer, true, State.PENDING, touchedAt = now))
        applyEarly(id, now)
    }

    private fun applyEarly(id: String, now: Long) {
        val (d, t) = early.remove(id) ?: return
        onProgress(id, d, t, now)
    }

    /** 进度：只更新认得且没结束的（迟到的进度不让结束的复活）。返回是否有变化 */
    fun onProgress(id: String, done: Long, total: Long, now: Long): Boolean {
        val old = get(id)
        if (old == null) {
            // 还不认得：记下最近一次，登记时补上
            early.remove(id)
            early[id] = done to total
            while (early.size > EARLY_MAX) early.remove(early.keys.first())
            return false
        }
        if (!old.state.live) return false
        put(
            old.copy(
                state = State.ACTIVE,
                done = done.coerceIn(0, maxOf(total, 0)),
                size = if (total > 0) total else old.size,
                expiresAtMs = 0,
                touchedAt = now,
            ),
        )
        return true
    }

    /**
     * 状态变化（每次都带名字、大小、对端）。结束了的不再变（同一 id 的迟到消息），只有一种例外：
     * DONE → CANCELLED（发送方发完后，对方「收齐前已取消」的通知才到，核心改记取消）。
     */
    fun onState(id: String, state: State, reason: String, name: String, size: Long, peer: String, outgoing: Boolean, now: Long): Boolean {
        val old = get(id)
        if (old != null && !old.state.live && !(old.state == State.DONE && state == State.CANCELLED)) return false
        val base = old ?: Item(id, name, size, peer, outgoing, state, touchedAt = now)
        put(
            base.copy(
                name = name.ifEmpty { base.name },
                size = if (size > 0) size else base.size,
                peer = peer.ifEmpty { base.peer },
                state = state,
                reason = reason,
                done = if (state == State.DONE) maxOf(size, base.size) else base.done,
                expiresAtMs = if (state == State.PENDING) base.expiresAtMs else 0,
                touchedAt = now,
                endedAt = if (state.live) 0 else now,
            ),
        )
        if (state == State.ACTIVE) applyEarly(id, now) else if (!state.live) early.remove(id)
        prune(now)
        return true
    }

    /**
     * 兜底：核心没报结局的收掉（待确认过了作废时刻一分钟、发出去一直没人取、传输中长时间没进度），
     * 结束满 [keepEndedMs] 的移除。返回这次被收掉的 id。
     */
    fun sweep(now: Long): List<String> {
        val gone = ArrayList<String>()
        for (i in list.indices) {
            val it = list[i]
            val reason = when {
                it.awaitingUser && it.expiresAtMs > 0 && now > it.expiresAtMs + EXPIRE_GRACE_MS -> REASON_EXPIRED
                it.state == State.PENDING && it.outgoing && now - it.touchedAt > staleOutgoingMs -> REASON_NO_RESPONSE
                it.state == State.ACTIVE && now - it.touchedAt > staleActiveMs -> REASON_STALLED
                else -> null
            } ?: continue
            list[i] = it.copy(state = State.FAILED, reason = reason, endedAt = now, touchedAt = now)
            gone += it.id
        }
        prune(now)
        return gone
    }

    private fun put(item: Item) {
        val i = list.indexOfFirst { it.id == item.id }
        if (i >= 0) list[i] = item else list += item
    }

    /** 结束满时限的移除；超出条数先挤最老的已结束项 */
    private fun prune(now: Long) {
        list.removeAll { !it.state.live && now - it.endedAt >= keepEndedMs }
        while (list.size > maxItems) {
            val i = list.indexOfFirst { !it.state.live }
            if (i < 0) break
            list.removeAt(i)
        }
    }

    companion object {
        const val MAX_ITEMS = 50
        /** 先到的进度最多记几份 */
        const val EARLY_MAX = 16
        const val KEEP_ENDED_MS = 3600_000L
        /** 传输中多久没有进度算中断（核心单块时限 30 秒） */
        const val STALE_ACTIVE_MS = 120_000L
        /** 发出去多久没人取算无响应（核心的文件源 6 分钟作废） */
        const val STALE_OUTGOING_MS = 7 * 60_000L
        /** 待确认过了作废时刻再等多久（核心自己会报，这里只兜底） */
        const val EXPIRE_GRACE_MS = 60_000L

        const val REASON_EXPIRED = "已过期"
        const val REASON_NO_RESPONSE = "对方未响应"
        const val REASON_STALLED = "传输中断"
    }
}
