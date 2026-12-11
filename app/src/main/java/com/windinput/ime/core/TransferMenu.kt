package com.windinput.ime.core

/** 互传记录页上的分组、副标题与操作可用性（纯判定，可测） */
object TransferMenu {

    /** 「清空记录」：至少有一条已结束的才可点；进行中与待确认的不算 */
    fun canClear(items: List<TransferBoard.Item>): Boolean = items.any { !it.state.live }

    /** 收到并已完成的记录才有所在文件夹可开 */
    fun canOpenFolder(item: TransferBoard.Item): Boolean = !item.outgoing && item.state == TransferBoard.State.DONE

    /** 还要有转存后的 URI 才能直接打开文件（没转存成功或重启后丢失则没有） */
    fun canOpenFile(item: TransferBoard.Item): Boolean = canOpenFolder(item) && item.openUri.isNotBlank()

    /** 列表分组：待本机确认的、进行中的（含等对方接收）、已结束的 */
    enum class Group(val title: String) {
        AWAITING("待接收"),
        LIVE("传输中"),
        RECENT("最近"),
    }

    fun groupOf(item: TransferBoard.Item): Group = when {
        item.awaitingUser -> Group.AWAITING
        item.state.live -> Group.LIVE
        else -> Group.RECENT
    }

    /** 按组排好、只留非空的组；组内保持原顺序（新到旧） */
    fun groups(items: List<TransferBoard.Item>): List<Pair<Group, List<TransferBoard.Item>>> {
        val by = items.groupBy(::groupOf)
        return Group.entries.mapNotNull { g -> by[g]?.let { g to it } }
    }

    /**
     * 行的副标题「来自 / 发给 X · 大小 · 状态」。[peer] 是已兜底的对方名，[stateLabel] 给已结束项的状态名
     * （与通知共用字符串资源）。待确认的状态写剩余秒数，传输中写百分比。
     */
    fun subtitle(item: TransferBoard.Item, now: Long, peer: String, stateLabel: (TransferBoard.State) -> String): String {
        val who = if (item.outgoing) "$TO $peer" else "$FROM $peer"
        val state = when {
            item.awaitingUser -> "${TransferPolicy.secondsLeft(item.expiresAtMs, now)} $EXPIRES"
            item.state == TransferBoard.State.ACTIVE -> "${TransferPolicy.percent(item.done, item.size)}%"
            item.state.live -> WAITING_PEER
            item.reason.isBlank() -> stateLabel(item.state)
            else -> "${stateLabel(item.state)}：${item.reason}"
        }
        return "$who · ${TransferPolicy.sizeText(item.size)} · $state"
    }

    /** 已结束项点开后的操作 */
    enum class Action(val label: String) {
        OPEN_FILE("打开"),
        OPEN_FOLDER("打开所在文件夹"),
        COPY_NAME("复制文件名"),
    }

    /** 已结束项可用的操作；进行中与待确认的没有（它们的操作直接在行上） */
    fun actions(item: TransferBoard.Item): List<Action> {
        if (item.state.live) return emptyList()
        return buildList {
            if (canOpenFile(item)) add(Action.OPEN_FILE)
            if (canOpenFolder(item)) add(Action.OPEN_FOLDER)
            add(Action.COPY_NAME)
        }
    }

    /** 行首图标的文件类别：按扩展名粗分 */
    enum class Kind { IMAGE, AUDIO, VIDEO, DOC, OTHER }

    fun kindOf(name: String): Kind {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            in IMAGE_EXT -> Kind.IMAGE
            in AUDIO_EXT -> Kind.AUDIO
            in VIDEO_EXT -> Kind.VIDEO
            in DOC_EXT -> Kind.DOC
            else -> Kind.OTHER
        }
    }

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "avif")
    private val AUDIO_EXT = setOf("mp3", "wav", "flac", "aac", "m4a", "ogg", "opus", "amr", "wma")
    private val VIDEO_EXT = setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "wmv", "flv")
    private val DOC_EXT = setOf(
        "txt", "md", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "csv", "json", "xml", "log", "rtf", "odt", "toml", "yaml", "yml",
    )

    const val CLEAR = "清空记录"
    const val CLEAR_ROW = "清空记录…"
    const val CLEAR_TITLE = "清空记录"
    const val CLEAR_TEXT = "只清掉已结束的记录，不删文件；进行中的保留。"
    const val OPEN_FOLDER = "打开接收文件夹"
    const val EMPTY = "暂无互传记录"
    const val FROM = "来自"
    const val TO = "发给"
    const val EXPIRES = "秒后过期"
    const val WAITING_PEER = "等待对方接收"
    const val NAME_COPIED = "已复制文件名"
}
