package com.windinput.ime.core

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.windinput.ime.R
import java.io.File

/**
 * 互传收到的文件：核心先落在应用私有目录（[privateDir]，免权限），这里转存到用户看得到的地方。
 *
 * - API 29+：MediaStore.Downloads，`Download/清风接收`，同名由系统去重；写成后删私有源文件。
 * - API < 29：不申请存储权限，挪到应用的外部媒体目录（[legacyDir]，`Android/media/<包名>/清风接收`），
 *   提示位置，经 FileProvider 打开。不用 `getExternalFilesDir`：那是用户目录，会被同步与备份带走。
 */
object ReceiveStore {

    /** 下载目录下的子目录名 */
    const val FOLDER = "清风接收"

    /** MediaStore 的相对路径（API 29+） */
    const val RELATIVE_PATH = "Download/$FOLDER"

    /** 核心回调里的 `kind`（与 wind-mobile `TRANSFER_KIND_*` 一致） */
    const val KIND_FILE = 0
    const val KIND_IMAGE = 1
    const val KIND_TEXT = 2

    private const val CHANNEL = "transfer"

    /** 核心落盘的私有接收目录 */
    fun privateDir(ctx: Context): File = File(ctx.filesDir, "transfer")

    /** API < 29 的存放目录：应用外部媒体目录，免权限、文件管理器看得到，卸载时随应用删除 */
    @Suppress("DEPRECATION")
    fun legacyDir(ctx: Context): File? = ctx.externalMediaDirs.firstOrNull()?.let { File(it, FOLDER) }

    /** 给用户看的存放位置 */
    fun locationLabel(ctx: Context): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ctx.getString(R.string.transfer_location_downloads)
        else ctx.getString(R.string.transfer_location_legacy, ctx.packageName)

    /** 按落盘名的扩展名定 MIME（名字由核心按种类定扩展名）；文本一律 text/plain */
    fun mimeFor(name: String, kind: Int): String {
        if (kind == KIND_TEXT) return "text/plain"
        return when (name.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            "txt" -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    /** `file` 是否直接位于 `dir` 下（规整后比较，防 `..` 与链接）；只转存核心自己落的文件 */
    fun isInside(dir: File, file: File): Boolean = try {
        file.canonicalFile.parentFile == dir.canonicalFile
    } catch (e: Exception) {
        false
    }

    /** `dir` 里不存在的文件：`a.png`、`a (2).png`… */
    fun uniqueFile(dir: File, name: String): File {
        val dot = name.lastIndexOf('.')
        val (stem, ext) = if (dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
        var f = File(dir, name)
        var n = 2
        while (f.exists()) {
            f = File(dir, "$stem ($n)$ext")
            n++
        }
        return f
    }

    /** 私有接收目录里的残留多久算过期：转存失败留下的 24 小时，没写完的 `.qfpart`（旧版 `.part`）10 分钟没动过 */
    const val STALE_MS = 24 * 3600_000L
    const val STALE_PART_MS = 10 * 60_000L

    fun isStale(name: String, lastModifiedMs: Long, nowMs: Long): Boolean {
        val age = nowMs - lastModifiedMs
        val part = name.endsWith(".qfpart") || name.endsWith(".part")
        return age > (if (part) STALE_PART_MS else STALE_MS)
    }

    /** 清掉 `dir` 里过期的残留（IO 线程调用），返回删了几个 */
    fun cleanStale(dir: File, nowMs: Long): Int =
        dir.listFiles().orEmpty().count { f -> f.isFile && isStale(f.name, f.lastModified(), nowMs) && f.delete() }

    /** 转存后的实际文件名（系统同名去重后可能变了）；查不到为 null（IO 线程调用） */
    fun displayName(ctx: Context, uri: Uri): String? = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    } catch (e: Exception) {
        null
    }

    /** 转存（IO 线程调用）。成功返回可打开的 Uri；失败时私有源文件保留 */
    fun publish(ctx: Context, src: File, name: String, mime: String): Result<Uri> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) publishDownloads(ctx, src, name, mime)
        else publishLegacy(ctx, src, name)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun publishDownloads(ctx: Context, src: File, name: String, mime: String): Uri {
        val resolver = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("下载目录建不了文件")
        try {
            val out = resolver.openOutputStream(uri) ?: error("下载目录写不了")
            out.use { o -> src.inputStream().use { it.copyTo(o) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        src.delete()
        return uri
    }

    private fun publishLegacy(ctx: Context, src: File, name: String): Uri {
        val dir = legacyDir(ctx) ?: error("外部存储不可用")
        if (!dir.isDirectory && !dir.mkdirs()) error("建不了目录")
        val dest = uniqueFile(dir, name)
        if (!src.renameTo(dest)) {
            src.copyTo(dest)
            src.delete()
        }
        return FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", dest)
    }

    /** 发一条「已收到」通知，点开用 ACTION_VIEW 打开；通知被关（或 13+ 没授权）返回 false，调用方改弹提示 */
    fun notifyReceived(ctx: Context, id: String, name: String, from: String, uri: Uri, mime: String): Boolean {
        val nm = NotificationManagerCompat.from(ctx)
        if (!nm.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, ctx.getString(R.string.transfer_channel_name), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(
            ctx,
            id.hashCode(),
            view,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(ctx.getString(R.string.transfer_received_title, name))
            .setContentText(ctx.getString(R.string.transfer_received_text, from, locationLabel(ctx)))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        return try {
            nm.notify(id.hashCode(), n)
            true
        } catch (e: SecurityException) {
            false
        }
    }
}
