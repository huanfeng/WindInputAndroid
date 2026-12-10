package com.windinput.ime.core

/** 接收页上的操作可用性（纯判定，可测） */
object TransferMenu {

    /** 「清空记录」：至少有一条已结束的才可点；进行中与待确认的不算 */
    fun canClear(items: List<TransferBoard.Item>): Boolean = items.any { !it.state.live }

    /** 收到并已完成的记录才有所在文件夹可开 */
    fun canOpenFolder(item: TransferBoard.Item): Boolean = !item.outgoing && item.state == TransferBoard.State.DONE

    /** 还要有转存后的 URI 才能直接打开文件（没转存成功或重启后丢失则没有） */
    fun canOpenFile(item: TransferBoard.Item): Boolean = canOpenFolder(item) && item.openUri.isNotBlank()

    const val CLEAR = "清空记录"
    const val CLEAR_TITLE = "清空记录"
    const val CLEAR_TEXT = "只清掉已结束的记录，不删文件；进行中的保留。"
    const val OPEN_FOLDER = "打开接收文件夹"
    const val OPEN_ITEM_FOLDER = "所在文件夹"
    const val OPEN_FILE = "打开文件"
    const val COPY_NAME = "复制文件名"
}
