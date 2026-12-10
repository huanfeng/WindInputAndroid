package com.windinput.ime.core

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 把点选取回的同步图片交给用户：当前输入框声明能收 PNG 就 `commitContent` 插入，否则（或插入失败）
 * 写进系统剪贴板。图片先写到 cacheDir/clip-images/（FileProvider 只开放这一个目录）。那是明文，
 * 故至多留 1 张、至多 2 分钟：下一次取图前、键盘收起（[clear]）、进程启动（构造时）都清掉，见 [ClipImages.expiredImages]。
 *
 * [write] 在同步线程上调用，插入要在主线程拿当前输入连接，故在主线程上做、最多等几秒。
 * 返回给用户的提示文案（成功）或 null（失败）。
 */
class ClipImageWriter(
    private val context: Context,
    private val editor: () -> Pair<InputConnection?, EditorInfo?>,
    /** 当前输入框的标识（主线程调用）；键盘收起为 null */
    private val token: () -> ClipImages.EditorToken?,
) {
    /** 点选图片时的输入框；取回后只往它里面插（见 [ClipImages.sameEditor]） */
    @Volatile
    private var tapped: ClipImages.EditorToken? = null

    /** 用户点选了图片（主线程）：记下当时的输入框 */
    fun arm() {
        tapped = token()
    }

    private val dir = File(context.cacheDir, "clip-images")
    private val main = Handler(Looper.getMainLooper())
    private val sweep = Runnable { prune(ClipImages.KEEP_IMAGES) }

    init {
        // 进程启动：上次留下的一律清掉
        prune(0)
    }

    fun write(png: ByteArray): String? {
        val file = try {
            prune(0)
            dir.mkdirs()
            File(dir, "img-${System.currentTimeMillis()}.png").also { it.writeBytes(png) }
        } catch (e: Exception) {
            Log.w(TAG, "write image cache failed", e)
            return null
        }
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        } catch (e: Exception) {
            Log.w(TAG, "file provider failed", e)
            return null
        }
        var result: String? = null
        val done = CountDownLatch(1)
        main.post {
            try {
                val (ic, info) = editor()
                // 取图期间换了输入框 / 应用：不往新的里插，放进剪贴板由用户决定
                val same = ClipImages.sameEditor(tapped, token())
                val committed = same && ic != null && info != null &&
                    ClipImages.editorAcceptsPng(EditorInfoCompat.getContentMimeTypes(info)) &&
                    InputConnectionCompat.commitContent(
                        ic,
                        info,
                        InputContentInfoCompat(uri, ClipDescription("图片", arrayOf("image/png")), null),
                        InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                        null,
                    )
                result = if (committed) {
                    ClipImages.COMMITTED
                } else {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newUri(context.contentResolver, "图片", uri))
                    ClipImages.ON_CLIPBOARD
                }
            } catch (e: Exception) {
                Log.w(TAG, "deliver image failed", e)
            } finally {
                done.countDown()
            }
        }
        done.await(5, TimeUnit.SECONDS)
        main.removeCallbacks(sweep)
        main.postDelayed(sweep, ClipImages.MAX_KEEP_MS)
        return result
    }

    /** 键盘收起：取回的图片一张不留（剪贴板里那条 URI 随之失效） */
    fun clear() {
        main.removeCallbacks(sweep)
        prune(0)
    }

    private fun prune(keep: Int) {
        try {
            val files = dir.listFiles().orEmpty().associateBy { it.name }
            val stale = ClipImages.expiredImages(
                files.values.map { it.name to it.lastModified() },
                System.currentTimeMillis(),
                keep,
            )
            stale.forEach { files[it]?.delete() }
        } catch (e: Exception) {
            Log.w(TAG, "prune image cache failed", e)
        }
    }

    private companion object {
        const val TAG = "ClipImageWriter"
    }
}
