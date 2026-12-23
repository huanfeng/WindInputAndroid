package com.windinput.ime.keyboard

import com.windinput.ime.core.UiEvent

/**
 * 键盘内提示的种类，决定停多久、打字时要不要等、要不要用警示色（docs/keyboard-notice-plan.md §2）。
 *
 * @param immediate 用户刚做的操作的回应：打字中也立即显示；其余等打完再显示
 */
enum class NoticeKind(val durationMs: Long, val immediate: Boolean, val warn: Boolean) {
    /** 操作做完了：加词、正在取图片 */
    DONE(2_000, immediate = true, warn = false),

    /** 用户刚做的操作没成。每次都要回应，不去重 */
    FAILED(4_000, immediate = true, warn = true),

    /** 后台来的消息：收到剪贴板 / 图片 / 文件 */
    MESSAGE(2_500, immediate = false, warn = false),

    /** 后台出的问题：接收失败、图片过大。同一句 60 秒内只报一次 */
    PROBLEM(4_000, immediate = false, warn = true),
}

/**
 * @param group 同组的消息合并计数（如「文字 + 设备名」）；null = 不合并
 * @param counted 合并后的文案，参数是条数
 */
class Notice(
    val kind: NoticeKind,
    val text: String,
    val group: String? = null,
    val counted: ((Int) -> String)? = null,
)

/**
 * 键盘内提示的排队规则（纯逻辑，时间由调用方传入）：一个显示位、一个等待位，不排长队。
 * 优先级：操作的回应 > 后台问题 > 后台消息。
 */
class NoticeQueue {

    private class Item(val notice: Notice, val at: Long, var count: Int = 1) {
        val text: String get() = if (count > 1) notice.counted?.invoke(count) ?: notice.text else notice.text
    }

    /** 一组消息上次开始显示的时刻，与此后没显示出来的条数 */
    private class Group(var shownAt: Long, var unseen: Int = 0)

    private var current: Item? = null
    private var until = 0L
    private var waiting: Item? = null
    private var composing = false
    private val groups = HashMap<String, Group>()
    private val problems = HashMap<String, Long>()

    val text: String? get() = current?.text
    val warn: Boolean get() = current?.notice?.kind?.warn == true

    /** 下次该调 [tick] 的时刻；null = 不用定时 */
    val wakeAt: Long? get() = if (current != null) until else null

    fun offer(n: Notice, now: Long) {
        advance(now)
        when (n.kind) {
            NoticeKind.DONE, NoticeKind.FAILED -> {
                current?.let(::giveWay)
                show(Item(n, now), now)
            }
            NoticeKind.PROBLEM -> {
                problems.values.removeAll { now - it >= PROBLEM_REPEAT_MS }
                if (problems.putIfAbsent(n.text, now) != null) return
                val item = Item(n, now)
                if (current?.notice?.kind == NoticeKind.MESSAGE && !composing) show(item, now) else waiting = item
            }
            NoticeKind.MESSAGE -> offerMessage(n, now)
        }
        advance(now)
    }

    private fun offerMessage(n: Notice, now: Long) {
        val g = n.group
        if (g != null) {
            // 正显示或正等着的同组消息：原地改条数
            val same = listOfNotNull(current, waiting).firstOrNull { it.notice.group == g }
            if (same != null) {
                same.count++
                if (same === current) until = maxOf(until, minOf(now + n.kind.durationMs, same.at + MERGE_MS))
                return
            }
            val seen = groups[g]
            // 刚提示过、已经消失：不再弹，条数并进下一次提示
            if (seen != null && now - seen.shownAt < MERGE_MS) {
                seen.unseen++
                return
            }
        }
        val item = Item(n, now, 1 + (g?.let { groups[it]?.unseen } ?: 0))
        val cur = current?.notice?.kind
        if (!composing && (cur == null && waiting == null || cur == NoticeKind.MESSAGE)) {
            show(item, now)
        } else if (waiting?.notice?.kind != NoticeKind.PROBLEM) {
            waiting = item
        }
    }

    /** 开始 / 结束打字（有没有未上屏的编码） */
    fun setComposing(on: Boolean, now: Long) {
        composing = on
        advance(now)
    }

    fun tick(now: Long) = advance(now)

    /** 撤掉这一句（事情做完了，结果用户自己看得到） */
    fun dismiss(text: String, now: Long) {
        if (current?.notice?.text == text) current = null
        advance(now)
    }

    /** 键盘收起：后台消息作废（内容在剪贴板面板里），没显示过的问题留到下次弹出 */
    fun onHidden() {
        current = null
        composing = false
        if (waiting?.notice?.kind != NoticeKind.PROBLEM) waiting = null
    }

    private fun show(item: Item, now: Long) {
        current = item
        until = now + item.notice.kind.durationMs
        item.notice.group?.let { groups[it] = Group(now) }
    }

    /** 让出显示位：后台来的退回等待位（问题优先），操作的回应过时就算了 */
    private fun giveWay(item: Item) {
        if (item.notice.kind.immediate) return
        if (waiting == null || item.notice.kind == NoticeKind.PROBLEM) waiting = item
    }

    private fun advance(now: Long) {
        current?.let {
            if (now >= until) {
                current = null
            } else if (composing && !it.notice.kind.immediate) {
                current = null
                giveWay(it)
            }
        }
        waiting?.let {
            if (it.notice.kind == NoticeKind.MESSAGE && now - it.at > STALE_MS) waiting = null
        }
        val next = waiting ?: return
        if (current == null && !composing) {
            waiting = null
            show(next, now)
        }
    }

    companion object {
        /** 同组消息在这段时间内只弹一次 */
        const val MERGE_MS = 10_000L
        /** 后台消息等这么久还没机会显示就作废 */
        const val STALE_MS = 10_000L
        const val PROBLEM_REPEAT_MS = 60_000L
    }
}

/** 引擎提示 → 键盘内提示。类别由核心给出（主仓 `session_output::NoticeKind`），不看文案。 */
object EngineNotice {

    /** null = 键盘开着时不提示：切方案、中英、标点等是用户自己按的，键面和条区已经变了 */
    fun toNotice(event: UiEvent.Notice): Notice? {
        val kind = when (event.kind) {
            UiEvent.Notice.Kind.STATUS -> return null
            UiEvent.Notice.Kind.INFO, UiEvent.Notice.Kind.SUCCESS -> NoticeKind.DONE
            UiEvent.Notice.Kind.ERROR -> NoticeKind.FAILED
        }
        // 只有一行：多行的（配置语法错误带文件路径）取第一行
        val line = event.text.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: return null
        return Notice(kind, line)
    }
}
