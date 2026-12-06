package com.windinput.ime.core

import android.content.Context
import java.io.File

/**
 * 分享来的文件不是普通文件（管道、套接字，如某些网盘提供方）时，先拷进这里再交给核心（核心要随机读）。
 * 拷完打开后立即删掉路径，描述符交给核心，核心关闭时空间即释放；崩溃留下的残留在建同步句柄时按 [isStale] 清掉。
 * 放 cacheDir：不进系统备份，空间紧时系统可回收。
 */
object TransferTemp {

    /** 多久没动过算残留（正在拷的文件修改时间一直在更新） */
    const val STALE_MS = 10 * 60_000L

    /** 拷之前至少要剩的空间（同核心 `SPACE_MARGIN`） */
    const val SPACE_MARGIN = 64L shl 20

    fun dir(ctx: Context): File = File(ctx.cacheDir, "transfer-tmp")

    fun isStale(lastModifiedMs: Long, nowMs: Long): Boolean = nowMs - lastModifiedMs > STALE_MS

    /** 剩余空间够不够拷 `size` 字节（未知大小按 0 算，拷的时候另有上限） */
    fun enoughSpace(free: Long, size: Long): Boolean = free >= maxOf(size, 0) + SPACE_MARGIN

    /** 清掉残留（IO 线程），返回删了几个 */
    fun cleanStale(dir: File, nowMs: Long): Int =
        dir.listFiles().orEmpty().count { f -> f.isFile && isStale(f.lastModified(), nowMs) && f.delete() }
}
