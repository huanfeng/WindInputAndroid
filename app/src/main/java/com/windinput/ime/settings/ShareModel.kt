package com.windinput.ime.settings

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Parcelable
import android.os.SystemClock
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.AndroidViewModel
import com.windinput.ime.BuildConfig
import com.windinput.ime.R
import com.windinput.ime.core.ClipGate
import com.windinput.ime.core.ClipImages
import com.windinput.ime.core.SyncHub
import com.windinput.ime.core.TransferBoard
import com.windinput.ime.core.TransferPolicy
import com.windinput.ime.core.TransferTemp
import uniffi.wind_android.ShareContent
import uniffi.wind_android.SharePeer
import uniffi.wind_android.ShareResult
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.Executors

/**
 * 「发送到」分享页的状态与流程（ViewModel：转屏不丢进度，也不会重复发送）。
 * 引擎会话由 Activity 的 onStart / onStop 成对开关（[onShown] / [onHidden]）；
 * 发送结果经 [SyncHub.sendTo] 回主线程，页面已销毁（[cleared]）时不再碰界面，只收尾。
 */
class ShareModel(app: Application) : AndroidViewModel(app) {

    enum class Phase { LOADING, PICK, SENDING, FAILED, SENT, REJECTED }

    data class Ui(
        val phase: Phase = Phase.PICK,
        /** 选设备时的说明 / 发送中、失败、完成、拒绝的文案 */
        val message: String = "",
        val peers: List<SharePeer> = emptyList(),
        /** 设备列表为空时的原因 / 等待提示 */
        val emptyHint: String = "",
        /** 发送过程中最终要关闭页面的延时（毫秒）；0 = 不自动关 */
        val autoCloseMs: Long = 0,
        /** 此刻能取消（读取 / 转码准备中；已交给引擎发送后取消不了） */
        val cancellable: Boolean = false,
        /** 文件发送的进度 0..1；null 为不定（准备中、等对方确认） */
        val progress: Float? = null,
        /** 正在发的文件的传输 id：有它时「取消」是取消这次传输（对方随之得知） */
        val transferId: String? = null,
    )

    var ui by mutableStateOf(Ui(phase = Phase.LOADING, cancellable = true))
        private set

    private val ctx: Context get() = getApplication()
    private val main = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "wind-share-prep") }

    private var inited = false
    private var cleared = false
    private var shown = false
    @Volatile
    private var prepCancelled = false

    /** 图片大小上限（MB）：在后台线程读设置后缓存，主线程只用缓存 */
    @Volatile
    private var maxMbCache = 50

    private var text: String? = null
    private var images: List<Uri> = emptyList()
    /** 任意文件（开关 any-file）：逐个原样发 */
    private var files: List<Uri> = emptyList()

    /** 单文件上限（MB）：后台读设置后缓存 */
    @Volatile
    private var fileMaxMbCache = SyncModel.TRANSFER_FILE_MAX_DEFAULT_MB

    /** 正在等结局的那份文件传输（观察 [SyncHub.board]） */
    private var watchingId: String? = null
    private val boardObserver: () -> Unit = { onBoard() }
    /** 文件发送被核心回 NotRunning 后已重试过一次（描述符已交出，重试要重新准备） */
    private var fileRetried = false
    private var idx = 0
    private var target: SharePeer? = null

    /** 本轮会话开始的时刻（判「8 秒仍无设备」、定期续租） */
    private var sessionAt = 0L
    private var leaseAt = 0L
    private var pollGen = 0

    private val tick = Runnable { poll() }

    /**
     * 分享来的意图只解析一次（进程被杀重建时 ViewModel 也是新的，意图仍在，所以按 [inited] 而不是 savedInstanceState 判）。
     * 主线程只做不碰外部进程的筛选；`getType`、provider 归属、读设置都在后台，回来再定流程。
     */
    fun init(intent: Intent) {
        if (inited) return
        inited = true
        ui = ui.copy(message = ctx.getString(R.string.share_loading))
        val mime = intent.type
        val (extraText, all) = ShareInput.readExtras(
            { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) },
            { streamsOf(intent) },
        )
        val screen = ShareInput.screen(all.map { ShareInput.StreamRef(it.scheme, it.authority) }, ctx.packageName)
        if (screen.reject != null) {
            reject(rejectText(screen.reject))
            return
        }
        val streams = screen.keep.map { all[it] }
        exec.execute {
            val mb = readMaxMb()
            fileMaxMbCache = SyncHub.clipSettings().fileMaxMb
            val res = ctx.contentResolver
            val own = streams.any { ownsProvider(it) }
            val mimes = if (own) emptyList() else streams.map { runCatching { res.getType(it) }.getOrNull() }
            main.post {
                if (cleared) return@post
                maxMbCache = mb
                if (own) {
                    reject(rejectText(ShareInput.Reject.UNSUPPORTED))
                    return@post
                }
                when (val p = ShareInput.plan(mime, extraText, mimes, BuildConfig.ANY_FILE)) {
                    is ShareInput.Plan.Reject -> reject(rejectText(p.reason))
                    is ShareInput.Plan.Text -> {
                        text = p.text
                        ready(ctx.getString(R.string.share_pick_hint_text))
                    }
                    is ShareInput.Plan.Images -> {
                        images = streams
                        ready(
                            if (streams.size == 1) ctx.getString(R.string.share_pick_hint_image)
                            else ctx.getString(R.string.share_pick_hint_images, streams.size),
                        )
                        preflight()
                    }
                    is ShareInput.Plan.Files -> {
                        files = streams
                        ready(
                            if (streams.size == 1) ctx.getString(R.string.share_pick_hint_file)
                            else ctx.getString(R.string.share_pick_hint_files, streams.size),
                        )
                        preflightFiles()
                    }
                }
            }
        }
    }

    private fun ready(message: String) {
        ui = ui.copy(phase = Phase.PICK, message = message, cancellable = false)
        if (shown) startSession()
    }

    /** 分享方可以写成别的 authority 但实际是本应用的 provider：交给包管理器核一遍（跨进程，后台调） */
    private fun ownsProvider(uri: Uri): Boolean {
        val auth = uri.authority?.substringAfterLast('@')?.substringBefore(':') ?: return false
        return try {
            ctx.packageManager.resolveContentProvider(auth, 0)?.packageName == ctx.packageName
        } catch (e: Throwable) {
            false
        }
    }

    /** 只收 content://：file:// 会让导出的分享页替别的应用去读本应用私有文件。取不出（坏包裹）当没有 */
    private fun streamsOf(intent: Intent): List<Uri> = try {
        when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Parcelable::class.java)
                    .orEmpty().filterIsInstance<Uri>()
            else -> emptyList()
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun rejectText(r: ShareInput.Reject): String = when (r) {
        ShareInput.Reject.EMPTY -> ctx.getString(R.string.share_reject_empty)
        ShareInput.Reject.UNSUPPORTED -> ctx.getString(R.string.share_reject_unsupported)
        ShareInput.Reject.TEXT_TOO_LONG -> ctx.getString(R.string.share_reject_text_too_long, ShareInput.MAX_TEXT_BYTES / 1024)
        ShareInput.Reject.TOO_MANY -> ctx.getString(R.string.share_reject_too_many, ShareInput.MAX_IMAGES)
    }

    private fun reject(msg: String) {
        ui = ui.copy(phase = Phase.REJECTED, message = msg, peers = emptyList(), emptyHint = "", cancellable = false)
        pollGen++
        main.removeCallbacks(tick)
        SyncHub.shareSessionEnd()
    }

    /** 读设置（碰核心句柄）：只在后台线程调 */
    private fun readMaxMb(): Int = SyncModel.clampImageMb(SyncHub.clipSettings().imageMaxMb)

    /** 点选设备之前先看一遍分享方声明的大小：明显超限的当场拒绝，不等到发送时才报 */
    private fun preflight() {
        val uris = images
        exec.execute {
            val mb = maxMbCache
            val max = ClipImages.maxBytes(mb)
            val tooBig = uris.any { declaredSize(it) > max }
            if (tooBig) main.post {
                if (!cleared && ui.phase == Phase.PICK) reject(ctx.getString(R.string.share_reject_image_too_large, mb))
            }
        }
    }

    /** 同 [preflight]：提供方声明的大小明显超过单文件上限的当场拒绝 */
    private fun preflightFiles() {
        val uris = files
        exec.execute {
            val mb = fileMaxMbCache
            val max = ShareInput.maxFileBytes(mb)
            val tooBig = uris.any { (queryMeta(ctx, it).second ?: -1L) > max }
            if (tooBig) main.post {
                if (!cleared && ui.phase == Phase.PICK) reject(ctx.getString(R.string.share_reject_file_too_large, mb))
            }
        }
    }

    private fun declaredSize(uri: Uri): Long = try {
        ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
    } catch (e: Throwable) {
        -1L
    }

    // ── 会话与设备列表 ──

    fun onShown() {
        shown = true
        if (ui.phase == Phase.PICK) startSession()
    }

    /** 页面离开前台（或销毁 / ViewModel 清理）：只在前台期间起过会话时才收，幂等 */
    fun onHidden() {
        if (!shown) return
        shown = false
        pollGen++
        main.removeCallbacks(tick)
        SyncHub.shareSessionEnd()
    }

    private fun startSession() {
        SyncHub.shareSessionStart(ctx)
        sessionAt = SystemClock.elapsedRealtime()
        leaseAt = sessionAt
        pollGen++
        main.removeCallbacks(tick)
        poll()
    }

    private fun poll() {
        if (cleared || !shown || ui.phase != Phase.PICK) return
        val gen = pollGen
        val now = SystemClock.elapsedRealtime()
        // 会话最长租期 5 分钟：停留久了续一次
        if (now - leaseAt > LEASE_RENEW_MS) {
            leaseAt = now
            SyncHub.shareSessionStart(ctx)
        }
        SyncHub.sharePeers { list ->
            if (cleared || gen != pollGen || ui.phase != Phase.PICK) return@sharePeers
            val online = list.filter { it.online }
            if (online.isNotEmpty()) {
                ui = ui.copy(peers = online, emptyHint = "")
                schedule()
            } else {
                SyncHub.shareStatus(ctx) { reason ->
                    if (cleared || gen != pollGen || ui.phase != Phase.PICK) return@shareStatus
                    ui = ui.copy(peers = emptyList(), emptyHint = emptyHint(reason, SystemClock.elapsedRealtime() - sessionAt))
                    schedule()
                }
            }
        }
    }

    private fun schedule() {
        main.removeCallbacks(tick)
        if (!cleared && shown && ui.phase == Phase.PICK) main.postDelayed(tick, POLL_MS)
    }

    private fun emptyHint(reason: ClipGate.ShareReason, elapsedMs: Long): String = ctx.getString(
        when (reason) {
            ClipGate.ShareReason.NoLan -> R.string.share_reason_no_lan
            ClipGate.ShareReason.SyncClipDisabled -> R.string.share_reason_clip_disabled
            ClipGate.ShareReason.NoKey -> R.string.share_reason_no_key
            // 引擎刚拉起时还没跑起来：先别报错
            ClipGate.ShareReason.NotRunning ->
                if (elapsedMs < STARTUP_GRACE_MS) R.string.share_searching else R.string.share_reason_not_running
            ClipGate.ShareReason.Ok -> if (elapsedMs >= NO_PEER_MS) R.string.share_no_peer else R.string.share_searching
        },
    )

    // ── 发送 ──

    fun onPeerClick(peer: SharePeer) {
        if (ui.phase != Phase.PICK || SyncHub.shareBusy) return
        target = peer
        pollGen++
        main.removeCallbacks(tick)
        step()
    }

    /** 发 `idx` 指的这一项；发完（或失败）再回到这里 / 收尾。多图逐张顺序发 */
    private fun step() {
        val peer = target ?: return
        if (cleared) return
        val total = total()
        if (idx >= total) {
            done(peer)
            return
        }
        val t = text
        ui = ui.copy(
            phase = Phase.SENDING,
            message = if (total > 1) ctx.getString(R.string.share_sending_progress, peer.name, idx + 1, total)
            else ctx.getString(R.string.share_sending, peer.name),
            // 图片要先读取转码，这段能取消；交给引擎后就取消不了了
            cancellable = t == null,
            progress = null,
            transferId = null,
        )
        if (files.isNotEmpty()) {
            stepFile(peer)
            return
        }
        if (t != null) {
            dispatch(peer, ShareContent.Text(t))
            return
        }
        // 多图：读取转码期间让会话续租（收尾可能已把会话收了，这里重新拉起）
        if (idx > 0) SyncHub.shareSessionStart(ctx)
        val uri = images[idx]
        val mb = maxMbCache
        prepCancelled = false
        exec.execute {
            val prepared = prepareImage(ctx, uri, mb) { prepCancelled || cleared }
            main.post {
                if (cleared || prepCancelled) return@post
                ui = ui.copy(cancellable = false)
                when (prepared) {
                    is Prepared.Image -> dispatch(peer, ShareContent.Image(prepared.bytes))
                    is Prepared.Fail -> fail(ctx.getString(prepared.res, *prepared.args.toTypedArray()))
                    is Prepared.File -> {
                        runCatching { prepared.pfd.close() }
                        fail(ctx.getString(R.string.share_err_failed))
                    }
                }
            }
        }
    }

    /** 取消读取 / 转码准备（界面随后关闭页面）；已交给引擎的发送取消不了 */
    fun cancelPrepare() {
        if (ui.cancellable) prepCancelled = true
    }

    // ── 任意文件（开关 any-file）：逐个准备、交给核心，等对方收完再发下一个 ──

    private fun stepFile(peer: SharePeer) {
        if (idx > 0) SyncHub.shareSessionStart(ctx)
        val uri = files[idx]
        val mb = fileMaxMbCache
        prepCancelled = false
        exec.execute {
            val prepared = prepareFile(ctx, uri, mb) { prepCancelled || cleared }
            main.post {
                if (cleared || prepCancelled) {
                    (prepared as? Prepared.File)?.pfd?.let { runCatching { it.close() } }
                    return@post
                }
                ui = ui.copy(cancellable = false)
                when (prepared) {
                    is Prepared.File -> dispatchFile(peer, prepared)
                    is Prepared.Fail -> fail(ctx.getString(prepared.res, *prepared.args.toTypedArray()))
                    is Prepared.Image -> fail(ctx.getString(R.string.share_err_failed))
                }
            }
        }
    }

    /** 交给核心。会话不在时 [SyncHub.sendFile] 不收，描述符还归这里：等会话就绪重发；核心回 NotRunning 时描述符已被收走，重新准备 */
    private fun dispatchFile(peer: SharePeer, f: Prepared.File, retried: Boolean = false) {
        val started = SyncHub.sendFile(peer.key, peer.name, f.pfd, f.name, f.size) { r ->
            if (cleared) return@sendFile
            when {
                r.result is ShareResult.Ok -> {
                    fileRetried = false
                    watch(r.id)
                }
                r.result is ShareResult.NotRunning && !fileRetried -> {
                    fileRetried = true
                    SyncHub.shareSessionStart(ctx)
                    main.postDelayed({ if (!cleared) step() }, ShareInput.RETRY_WAIT_MS / 2)
                }
                else -> fail(fileResultText(r.result))
            }
        }
        if (started) return
        if (retried) {
            runCatching { f.pfd.close() }
            fail(ctx.getString(R.string.share_err_interrupted))
            return
        }
        SyncHub.shareSessionStart(ctx)
        val t0 = SystemClock.elapsedRealtime()
        fun check() {
            if (cleared) {
                runCatching { f.pfd.close() }
                return
            }
            SyncHub.shareReady(ctx) { ok ->
                if (cleared) {
                    runCatching { f.pfd.close() }
                    return@shareReady
                }
                when (ShareInput.retryDecision(SystemClock.elapsedRealtime() - t0, ok)) {
                    ShareInput.Retry.SEND -> dispatchFile(peer, f, retried = true)
                    ShareInput.Retry.WAIT -> main.postDelayed({ check() }, ShareInput.RETRY_POLL_MS)
                    ShareInput.Retry.GIVE_UP -> {
                        runCatching { f.pfd.close() }
                        fail(ctx.getString(R.string.share_err_interrupted))
                    }
                }
            }
        }
        check()
    }

    /** 盯着这份传输的进度与结局：收完发下一个，被拒 / 取消 / 失败则停 */
    private fun watch(id: String) {
        watchingId = id
        ui = ui.copy(transferId = id, cancellable = false)
        SyncHub.observeTransfers(boardObserver)
        onBoard()
    }

    private fun unwatch() {
        watchingId = null
        SyncHub.unobserveTransfers(boardObserver)
    }

    private fun onBoard() {
        val id = watchingId ?: return
        if (cleared) return
        val peer = target ?: return
        val item = SyncHub.board.get(id) ?: return
        val total = total()
        val prefix = if (total > 1) "（${idx + 1}/$total）" else ""
        when (item.state) {
            TransferBoard.State.PENDING -> ui = ui.copy(
                message = ctx.getString(R.string.share_waiting_accept, peer.name) + prefix,
                progress = null,
            )
            TransferBoard.State.ACTIVE -> {
                val pct = TransferPolicy.percent(item.done, item.size)
                ui = ui.copy(
                    message = ctx.getString(R.string.share_file_progress, peer.name, item.name, pct) + prefix,
                    progress = pct / 100f,
                )
            }
            TransferBoard.State.DONE -> {
                unwatch()
                idx++
                step()
            }
            TransferBoard.State.REJECTED, TransferBoard.State.CANCELLED, TransferBoard.State.FAILED -> {
                unwatch()
                ui = ui.copy(transferId = null, progress = null)
                fail(stateFailText(item))
            }
        }
    }

    /** 取消正在发的文件（对方随之得知）；结局随核心报来 */
    fun cancelTransfer() {
        val id = ui.transferId ?: return
        ui = ui.copy(message = ctx.getString(R.string.share_file_cancelling))
        SyncHub.transferCancel(id) { err ->
            if (err != null && !cleared) Toast.makeText(ctx, ctx.getString(R.string.transfer_op_failed, err), Toast.LENGTH_SHORT).show()
        }
    }

    private fun stateFailText(item: TransferBoard.Item): String {
        val base = ctx.getString(
            when (item.state) {
                TransferBoard.State.REJECTED -> R.string.transfer_state_rejected
                TransferBoard.State.CANCELLED -> R.string.transfer_state_cancelled
                else -> R.string.transfer_state_failed
            },
        )
        return if (item.reason.isBlank()) base else "$base：${item.reason}"
    }

    private fun fileResultText(r: ShareResult): String = when (r) {
        is ShareResult.TooLarge -> ctx.getString(R.string.share_reject_file_too_large, r.maxMb.toInt())
        is ShareResult.Empty -> ctx.getString(R.string.share_reject_file_empty)
        else -> resultText(r)
    }

    /**
     * 发一项。会话不在（两张之间收尾结束收掉了）或引擎还没起（NotRunning）时不立即报中断：
     * 先拉起会话，等就绪（最多 [ShareInput.RETRY_WAIT_MS]，主线程 Handler 轮询）后重发一次。
     */
    private fun dispatch(peer: SharePeer, what: ShareContent, retried: Boolean = false) {
        val started = SyncHub.sendTo(peer.key, what) { r ->
            if (cleared) {
                // 页面已关：不再发下一张，只把完成的结果告诉用户
                if (r is ShareResult.Ok && idx + 1 >= total()) {
                    Toast.makeText(ctx, ctx.getString(R.string.share_sent, peer.name), Toast.LENGTH_SHORT).show()
                }
                return@sendTo
            }
            when {
                r is ShareResult.Ok -> {
                    idx++
                    step()
                }
                r is ShareResult.NotRunning && !retried -> awaitSessionThenSend(peer, what)
                else -> fail(resultText(r))
            }
        }
        if (!started) {
            if (retried) fail(ctx.getString(R.string.share_err_interrupted)) else awaitSessionThenSend(peer, what)
        }
    }

    private fun awaitSessionThenSend(peer: SharePeer, what: ShareContent) {
        SyncHub.shareSessionStart(ctx)
        val t0 = SystemClock.elapsedRealtime()
        fun check() {
            if (cleared) return
            SyncHub.shareReady(ctx) { ok ->
                if (cleared) return@shareReady
                when (ShareInput.retryDecision(SystemClock.elapsedRealtime() - t0, ok)) {
                    ShareInput.Retry.SEND -> dispatch(peer, what, retried = true)
                    ShareInput.Retry.WAIT -> main.postDelayed({ check() }, ShareInput.RETRY_POLL_MS)
                    ShareInput.Retry.GIVE_UP -> fail(ctx.getString(R.string.share_err_interrupted))
                }
            }
        }
        check()
    }

    private fun total(): Int = when {
        text != null -> 1
        files.isNotEmpty() -> files.size
        else -> images.size
    }

    private fun fail(reason: String) {
        val total = total()
        val partial = if (files.isNotEmpty()) R.string.share_failed_partial_files else R.string.share_failed_partial
        val msg = if (total > 1 && idx > 0) ctx.getString(partial, idx, total, reason) else reason
        ui = ui.copy(phase = Phase.FAILED, message = msg, progress = null, transferId = null)
    }

    private fun done(peer: SharePeer) {
        val total = total()
        val isImage = text == null
        ui = ui.copy(
            phase = Phase.SENT,
            message = when {
                total <= 1 -> ctx.getString(R.string.share_sent, peer.name)
                files.isNotEmpty() -> ctx.getString(R.string.share_sent_files, peer.name, total)
                else -> ctx.getString(R.string.share_sent_images, peer.name, total)
            },
            autoCloseMs = if (isImage) 2500 else 1200,
            progress = null,
            transferId = null,
        )
    }

    /** 失败后重试：失败时会话已结束，必须重新起会话；多图从失败的那张接着发 */
    fun retry() {
        if (ui.phase != Phase.FAILED) return
        ui = ui.copy(phase = Phase.PICK, peers = emptyList(), emptyHint = ctx.getString(R.string.share_searching))
        if (shown) startSession()
    }

    private fun resultText(r: ShareResult): String = when (r) {
        is ShareResult.Ok -> ""
        is ShareResult.NoPeer -> ctx.getString(R.string.share_err_no_peer)
        is ShareResult.Offline -> ctx.getString(R.string.share_err_offline)
        is ShareResult.TooLarge -> ctx.getString(R.string.share_reject_image_too_large, r.maxMb.toInt())
        is ShareResult.TooLong -> ctx.getString(R.string.share_reject_text_too_long, r.maxKb.toInt())
        is ShareResult.Disabled -> ctx.getString(R.string.share_err_disabled)
        is ShareResult.NotRunning -> ctx.getString(R.string.share_err_not_running)
        is ShareResult.Empty -> ctx.getString(R.string.share_reject_empty)
        is ShareResult.Failed -> ctx.getString(R.string.share_err_failed)
    }

    override fun onCleared() {
        cleared = true
        // 发出去的文件照常传完（前台服务显示进度），这里只是不再盯着
        unwatch()
        main.removeCallbacks(tick)
        exec.shutdown()
        onHidden()
    }

    // ── 图片读取，必要时转 PNG（后台线程） ──

    sealed class Prepared {
        /** 要发的图片字节：原文件或转成的 PNG */
        class Image(val bytes: ByteArray) : Prepared()
        /** 要发的文件：已打开的普通文件（交给核心前归这里，用不上要关） */
        class File(val pfd: ParcelFileDescriptor, val name: String, val size: Long) : Prepared()
        class Fail(val res: Int, val args: List<Any> = emptyList()) : Prepared()
    }

    companion object {
        private const val POLL_MS = 1000L
        private const val NO_PEER_MS = 8000L
        private const val STARTUP_GRACE_MS = 4000L
        private const val LEASE_RENEW_MS = 4 * 60 * 1000L

        /** 读取 + 转码这一整段的总时限：慢流（网络盘 / 卡死的提供方）不会一直占着页面 */
        const val PREP_TIMEOUT_MS = 30_000L

        private class PrepAbort(val timeout: Boolean) : Exception()

        /** 提供方给的 (显示名, 大小)；查不到为 null（后台线程） */
        fun queryMeta(ctx: Context, uri: Uri): Pair<String?, Long?> = try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return@use null to null
                val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getString)
                val sz = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
                n to sz
            } ?: (null to null)
        } catch (e: Exception) {
            null to null
        }

        /**
         * 准备一个任意文件（后台线程）：普通文件直接交描述符；管道之类先流式拷进 [TransferTemp]（封顶单文件上限，
         * 拷完打开、删路径）再交。名字取 DISPLAY_NAME，大小普通文件取描述符实际长度、否则取 SIZE 列。
         */
        fun prepareFile(ctx: Context, uri: Uri, maxMb: Int, cancelled: () -> Boolean = { false }): Prepared {
            val max = ShareInput.maxFileBytes(maxMb)
            val tooLarge = Prepared.Fail(R.string.share_reject_file_too_large, listOf(maxMb))
            val (display, column) = queryMeta(ctx, uri)
            val name = ShareInput.fileName(display, uri.lastPathSegment)
            if (column != null && column > max) return tooLarge
            val pfd = try {
                ctx.contentResolver.openFileDescriptor(uri, "r")
            } catch (e: Exception) {
                null
            } ?: return Prepared.Fail(R.string.share_reject_file_read)
            return try {
                val st = Os.fstat(pfd.fileDescriptor)
                val regular = OsConstants.S_ISREG(st.st_mode)
                val size = ShareInput.fileSize(column, st.st_size, regular)
                when (ShareInput.fileStep(regular, size, max)) {
                    ShareInput.FileStep.TOO_LARGE -> {
                        pfd.close()
                        tooLarge
                    }
                    ShareInput.FileStep.DIRECT -> Prepared.File(pfd, name, size)
                    ShareInput.FileStep.COPY -> copyToTemp(ctx, pfd, name, size, max, maxMb, cancelled)
                }
            } catch (e: Exception) {
                runCatching { pfd.close() }
                Prepared.Fail(R.string.share_reject_file_read)
            }
        }

        /** 不是普通文件：拷进私有临时文件，打开后删掉路径（描述符关闭时空间即释放）。`pfd` 在这里关 */
        private fun copyToTemp(
            ctx: Context,
            pfd: ParcelFileDescriptor,
            name: String,
            size: Long,
            max: Long,
            maxMb: Int,
            cancelled: () -> Boolean,
        ): Prepared {
            val dir = TransferTemp.dir(ctx)
            var tmp: File? = null
            try {
                if (!dir.isDirectory && !dir.mkdirs()) return Prepared.Fail(R.string.share_reject_file_read)
                if (!TransferTemp.enoughSpace(dir.usableSpace, size)) return Prepared.Fail(R.string.share_reject_no_space)
                val f = File.createTempFile("send-", ".tmp", dir).also { tmp = it }
                val copied = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { ins ->
                    FileOutputStream(f).use { out -> ShareInput.copyCapped(ins, out, max, cancelled) }
                }
                return when (copied) {
                    is ShareInput.Copied.TooLarge -> Prepared.Fail(R.string.share_reject_file_too_large, listOf(maxMb))
                    is ShareInput.Copied.Cancelled -> Prepared.Fail(R.string.share_err_interrupted)
                    is ShareInput.Copied.Ok -> {
                        val copy = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                        Prepared.File(copy, name, copied.bytes)
                    }
                }
            } catch (e: Exception) {
                Log.w("ShareModel", "copy shared file failed", e)
                return Prepared.Fail(R.string.share_reject_file_read)
            } finally {
                runCatching { pfd.close() }
                // 成功时描述符已打开，删路径不影响读；失败时直接清掉
                tmp?.delete()
            }
        }

        /** 读取 / 转码图片（后台线程）；`cancelled` 在读流的每一块之间查，已取消就放弃 */
        fun prepareImage(ctx: Context, uri: Uri, maxMb: Int, cancelled: () -> Boolean = { false }): Prepared {
            val max = ClipImages.maxBytes(maxMb)
            val tooLarge = Prepared.Fail(R.string.share_reject_image_too_large, listOf(maxMb))
            val deadline = SystemClock.elapsedRealtime() + PREP_TIMEOUT_MS
            return try {
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { readCapped(it, max, deadline, cancelled) }
                    ?: return Prepared.Fail(R.string.share_reject_image_read)
                if (bytes.size > max) return tooLarge
                when (ShareInput.imageStep(ShareInput.sniffImageMime(bytes), bytes.size.toLong(), max)) {
                    ShareInput.ImageStep.TOO_LARGE -> tooLarge
                    ShareInput.ImageStep.PASS -> {
                        // 认得的格式原样发，但尺寸也要在上限内（畸形声明巨大尺寸的文件对端解不了）
                        val b = bounds(bytes)
                        when {
                            b == null -> Prepared.Fail(R.string.share_reject_bad_image)
                            ShareInput.sampleSize(b.first, b.second) == null -> Prepared.Fail(R.string.share_reject_image_dims)
                            ShareInput.passThrough(b.first, b.second) -> Prepared.Image(bytes)
                            else -> {
                                // 像素超预算：缩小转码
                                val png = toPng(bytes) ?: return Prepared.Fail(R.string.share_reject_bad_image)
                                if (png.size > max) tooLarge else Prepared.Image(png)
                            }
                        }
                    }
                    ShareInput.ImageStep.CONVERT -> {
                        val png = toPng(bytes) ?: return Prepared.Fail(R.string.share_reject_bad_image)
                        if (png.size > max) tooLarge else Prepared.Image(png)
                    }
                }
            } catch (e: OutOfMemoryError) {
                Prepared.Fail(R.string.share_reject_image_oom)
            } catch (e: PrepAbort) {
                Prepared.Fail(if (e.timeout) R.string.share_reject_image_timeout else R.string.share_reject_image_read)
            } catch (e: Exception) {
                Prepared.Fail(R.string.share_reject_image_read)
            }
        }

        /** 最多读 `max + 1` 字节：超了就够判断「超限」，不把更大的文件整个读进内存；超时 / 取消抛 [PrepAbort] */
        private fun readCapped(ins: InputStream, max: Long, deadline: Long, cancelled: () -> Boolean): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (total <= max) {
                if (cancelled()) throw PrepAbort(false)
                if (SystemClock.elapsedRealtime() > deadline) throw PrepAbort(true)
                val n = ins.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
            }
            return out.toByteArray()
        }

        private fun bounds(bytes: ByteArray): Pair<Int, Int>? {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            return if (o.outWidth > 0 && o.outHeight > 0) o.outWidth to o.outHeight else null
        }

        /** 先读尺寸再按像素预算缩放采样解码，按 EXIF 转正后编成 PNG；解不出返回 null */
        private fun toPng(bytes: ByteArray): ByteArray? {
            val (w, h) = bounds(bytes) ?: return null
            val sample = ShareInput.sampleSize(w, h) ?: return null
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp: Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
            val rotated = rotateByExif(bmp, bytes)
            if (rotated !== bmp) {
                bmp.recycle()
                bmp = rotated
            }
            val out = ByteArrayOutputStream()
            val ok = bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            return if (ok) out.toByteArray() else null
        }

        private fun rotateByExif(bmp: Bitmap, bytes: ByteArray): Bitmap {
            val degrees = try {
                when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } catch (e: Exception) {
                0f
            }
            if (degrees == 0f) return bmp
            return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
        }
    }
}
