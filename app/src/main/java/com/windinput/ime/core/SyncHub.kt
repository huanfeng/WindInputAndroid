package com.windinput.ime.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.windinput.ime.BuildConfig
import com.windinput.ime.R
import com.windinput.ime.keyboard.NoticeKind
import com.windinput.ime.WindInputApp
import com.windinput.ime.settings.CoreAccess
import com.windinput.ime.settings.SyncModel
import com.windinput.ime.settings.TransferActivity
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import uniffi.wind_android.ClipListener
import uniffi.wind_android.MobileSyncHandle
import uniffi.wind_android.ShareContent
import uniffi.wind_android.ShareFileResult
import uniffi.wind_android.ShareResult
import uniffi.wind_android.SharePeer
import uniffi.wind_android.SyncException
import uniffi.wind_android.WindCore

/**
 * 数据同步句柄：进程内唯一，与核心（[RustSession] 单例）同生命周期。
 *
 * 状态目录取核心的本地目录（[DataDirs.localRoot]，即构造 WindCore 的 `local_root`），
 * 同步的设置、状态、机密都在其下 `sync/`；用户目录与核心的 `user_root` 同一个。
 * 备份规则排除了 `rust/data/WindInput/sync/`（见 res/xml/backup_rules.xml）。
 *
 * 局域网剪贴板同步（设计 docs/design/sync-clipboard.md §5.3、「Android 耗电」，主仓）：引擎在核心里，
 * 只在键盘显示、亮屏、连着 Wi-Fi、以太网或开着热点时运行，键盘收起 15 秒后才停（判定在 [ClipGate]，接线见 [keyboardShown]）；
 * 引擎在跑期间持有 Wi-Fi 组播锁（不持有时多数机型的 Wi-Fi 会滤掉 mDNS 组播包）。
 * 设置页的配对窗口 / 加入框开着时也持有（[holdMulticast]）。不用 WakeLock 与闹钟。
 *
 * 互传任意文件（开关 any-file，[BuildConfig.ANY_FILE]）：核心报来的待确认、进度、状态拼进 [board]；有没结束的传输时
 * 引擎保持运行（熄屏也不停），有传输进行时起前台服务 [TransferService]；待确认的发带「接受 / 拒绝」的通知。
 */
object SyncHub {

    private const val TAG = "SyncHub"

    @Volatile
    private var handle: MobileSyncHandle? = null
    private val kicking = AtomicBoolean(false)

    /** 输入法服务一侧的剪贴板收件与写入 */
    interface ClipHost {
        /** 收到一条同步来的剪贴板（主线程）。`notify` 为该不该提示；提示不得带正文 */
        fun onClipReceived(id: String, from: String, text: String, notify: Boolean)

        /** 「自动写入系统剪贴板」：同步线程上调用，返回是否写成 */
        fun writeClipboard(text: String): Boolean

        /** 收到一张图片的预告（主线程）：只有缩略图，点选后再 [fetchImage] */
        fun onImageOffered(id: String, from: String, size: Int, thumb: ByteArray, notify: Boolean)

        /** 点选的图片取回来了（同步线程）：插入当前输入框或写系统剪贴板，返回是否成功 */
        fun writeImage(png: ByteArray): Boolean

        /** 一句提示（主线程），不含内容；[kind] 决定键盘开着时怎么显示 */
        fun onNotice(text: String, kind: NoticeKind)

        /** 「同步剪贴板」已关（主线程）：清掉同步来的条目 */
        fun onClipDisabled() {}
    }

    @Volatile
    private var clipHost: ClipHost? = null
    private val clipListenerSet = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())

    /** 构造句柄时的应用上下文：互传收到文件后转存、发通知用 */
    @Volatile
    private var appCtx: Context? = null

    /** 互传文件转存（拷贝可能较久，不占同步线程） */
    private val publishExec = Executors.newSingleThreadExecutor { Thread(it, "wind-transfer-publish") }

    /** 剪贴板引擎启停排成一条队：快速弹出收起时先后不乱 */
    private val clipExec = Executors.newSingleThreadExecutor { Thread(it, "wind-clip-gate") }

    private val multicastHolders = HashSet<String>()
    private var multicastLock: WifiManager.MulticastLock? = null

    @Synchronized
    fun get(context: Context, core: WindCore, dirs: DataDirs): MobileSyncHandle {
        handle?.let { return it }
        // 设置里没填名称时，核心用它们作默认显示名并派生设备号
        val name = runCatching {
            Settings.Global.getString(context.applicationContext.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull().orEmpty().trim()
        val model = SyncModel.deviceModel(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty())
        val app = context.applicationContext
        appCtx = app
        val recvDir = ReceiveStore.privateDir(app)
        val recv = recvDir.absolutePath
        // 清掉上次转存失败或中断留下的过期文件
        publishExec.execute {
            val now = System.currentTimeMillis()
            val n = ReceiveStore.cleanStale(recvDir, now) + TransferTemp.cleanStale(TransferTemp.dir(app), now)
            if (n > 0) Log.i(TAG, "removed $n stale transfer files")
        }
        return MobileSyncHandle(core, dirs.userRoot.absolutePath, dirs.localRoot.absolutePath, name, model, recv)
            .also { handle = it }
    }

    /** 输入法服务创建 / 销毁时接上、断开（null） */
    fun attachClip(host: ClipHost?) {
        clipHost = host
    }

    private fun ensureClipListener(h: MobileSyncHandle) {
        if (!clipListenerSet.compareAndSet(false, true)) return
        h.setClipListener(object : ClipListener {
            override fun onClipReceived(id: String, fromName: String, text: String, notify: Boolean) {
                main.post { clipHost?.onClipReceived(id, fromName, text, notify) }
            }

            override fun writeClipboard(text: String): Boolean = clipHost?.writeClipboard(text) ?: false

            override fun onImageOffered(id: String, fromName: String, size: UInt, thumbPng: ByteArray, notify: Boolean) {
                main.post { clipHost?.onImageOffered(id, fromName, size.toInt(), thumbPng, notify) }
            }

            override fun writeImage(png: ByteArray): Boolean = clipHost?.writeImage(png) ?: false

            override fun onNotice(text: String) {
                main.post { clipHost?.onNotice(text, NoticeKind.PROBLEM) }
            }

            override fun onTransferDone(
                id: String,
                fromName: String,
                name: String,
                size: ULong,
                kind: UByte,
                path: String,
                toClipboard: Boolean,
            ) {
                val app = appCtx ?: return
                // 短文本：核心已经写进剪贴板，只提示
                if (toClipboard) {
                    main.post { transferNotice(app, app.getString(R.string.transfer_text_to_clipboard), NoticeKind.MESSAGE) }
                    return
                }
                if (!BuildConfig.ANY_FILE) {
                    publishExec.execute { publishReceived(app, id, fromName, name, kind.toInt(), path) }
                    return
                }
                // 大文件转存要拷很久：转存期间前台服务保活，转完再释放
                main.post {
                    publishing++
                    onBoardChanged()
                    publishExec.execute {
                        try {
                            publishReceived(app, id, fromName, name, kind.toInt(), path)
                        } finally {
                            main.post {
                                publishing--
                                onBoardChanged()
                            }
                        }
                    }
                }
            }

            override fun onTransferFailed(fromName: String, reason: String) {
                val app = appCtx ?: return
                main.post { transferNotice(app, app.getString(R.string.transfer_failed, reason), NoticeKind.PROBLEM) }
            }

            override fun onTransferPending(id: String, fromName: String, name: String, size: ULong, expiresAtMs: ULong, risky: Boolean) {
                if (!BuildConfig.ANY_FILE) return
                main.post {
                    val now = System.currentTimeMillis()
                    if (board.onPending(id, fromName, name, size.toSafeLong(), expiresAtMs.toSafeLong(), risky, now)) {
                        board.get(id)?.let(::promptPending)
                        onBoardChanged()
                    }
                }
            }

            override fun onTransferProgress(id: String, done: ULong, total: ULong, outgoing: Boolean) {
                if (!BuildConfig.ANY_FILE) return
                main.post {
                    if (board.onProgress(id, done.toSafeLong(), total.toSafeLong(), System.currentTimeMillis())) onBoardChanged()
                }
            }

            override fun onTransferState(
                id: String,
                state: UByte,
                reason: String,
                name: String,
                size: ULong,
                peer: String,
                outgoing: Boolean,
            ) {
                if (!BuildConfig.ANY_FILE) return
                val st = TransferBoard.State.of(state.toInt()) ?: return
                main.post {
                    val now = System.currentTimeMillis()
                    if (board.onState(id, st, reason, name, size.toSafeLong(), peer, outgoing, now)) {
                        if (st != TransferBoard.State.PENDING) appCtx?.let { TransferNotify.cancelPending(it, id) }
                        onBoardChanged()
                    }
                }
            }
        })
    }

    private fun ULong.toSafeLong(): Long = if (this > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else toLong()

    // ── 互传任意文件（开关 any-file）：列表、通知、前台服务、接收页。以下都在主线程 ──

    /** 进行中、待确认与最近结束的传输（主线程读写） */
    val board = TransferBoard()
    private val transferObservers = LinkedHashSet<() -> Unit>()
    /** 接受、拒绝、取消要拨对端：排成一条队，不占主线程 */
    private val transferExec = Executors.newSingleThreadExecutor { Thread(it, "wind-transfer-op") }
    private val fg = TransferPolicy.FgTracker()
    private var fgRefreshAt = 0L
    /** 收妥后正在转存到下载目录的份数（开关 any-file 时计入前台服务保活） */
    private var publishing = 0
    private val sweepTimer = Runnable {
        if (board.sweep(System.currentTimeMillis()).isNotEmpty() || board.holdsEngine()) onBoardChanged()
    }

    /** 清空已结束的互传记录（主线程）；进行中的保留 */
    fun clearEndedTransfers(): Int {
        val n = board.clearEnded()
        if (n > 0) onBoardChanged()
        return n
    }

    /** 列表变化时回调（主线程）；页面关时撤掉 */
    fun observeTransfers(l: () -> Unit) {
        transferObservers += l
    }

    fun unobserveTransfers(l: () -> Unit) {
        transferObservers -= l
    }

    /** 列表变了：引擎保活、前台服务、兜底扫描、通知界面 */
    private fun onBoardChanged() {
        val app = appCtx ?: return
        applyGate(gate.onTransferHold(board.holdsEngine()))
        syncForeground(app)
        main.removeCallbacks(sweepTimer)
        if (board.holdsEngine()) main.postDelayed(sweepTimer, SWEEP_MS)
        for (l in transferObservers.toList()) l()
    }

    /** 前台服务要保活的份数：进行中的传输 + 正在转存的（主线程） */
    fun foregroundDemand(): Int = board.activeCount() + publishing

    /** 前台服务的通知（主线程） */
    fun foregroundNotification(ctx: Context) = TransferNotify.progress(ctx, board, publishing)

    private fun syncForeground(app: Context) {
        when (fg.onDemand(foregroundDemand())) {
            TransferPolicy.FgCmd.START -> {
                if (!TransferService.start(app)) fg.onStartRefused()
                fgRefreshAt = SystemClock.elapsedRealtime()
            }
            TransferPolicy.FgCmd.REFRESH -> {
                val now = SystemClock.elapsedRealtime()
                if (now - fgRefreshAt >= FG_REFRESH_MS) {
                    fgRefreshAt = now
                    TransferNotify.refreshProgress(app, board, publishing)
                }
            }
            // 不直接 stopService：交给服务先 startForeground 再自己停
            TransferPolicy.FgCmd.REEVALUATE -> if (!TransferService.reevaluate(app)) {
                // 发不出去：撤掉可能挂着的前台通知，别让它常驻
                fg.onReevaluateFailed()
                TransferNotify.cancelForeground(app)
            }
            TransferPolicy.FgCmd.NONE -> {}
        }
    }

    /** 服务处理完一条命令（服务的 onStartCommand 调） */
    fun onServiceStep(step: TransferPolicy.Svc) = fg.onServiceStep(step)

    /** 服务起前台失败或到了时长上限：这一轮不再起 */
    fun onServiceDegraded() = fg.onServiceDegraded()

    /** 服务销毁了 */
    fun onServiceStopped() = fg.onServiceStopped()

    /** 待确认：发带按钮的通知；通知不可用时提示一句，键盘开着就直接打开接收页 */
    private fun promptPending(item: TransferBoard.Item) {
        val app = appCtx ?: return
        if (TransferNotify.pending(app, item)) return
        val peer = item.peer.ifBlank { app.getString(R.string.transfer_peer_unknown) }
        transferNotice(app, app.getString(R.string.transfer_pending_toast, peer, item.name, TransferPolicy.sizeText(item.size)), NoticeKind.PROBLEM)
        if (keyboardUp) {
            try {
                app.startActivity(
                    Intent(app, TransferActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        .putExtra(TransferActivity.EXTRA_ID, item.id),
                )
            } catch (e: Throwable) {
                Log.w(TAG, "open transfer page failed", e)
            }
        }
    }

    /** 接受待确认的（后台做，结果回主线程：null 为成功，否则是可展示的原因） */
    fun transferAccept(id: String, done: (String?) -> Unit) = transferOp(done) { it.transferAccept(id) }

    fun transferReject(id: String, done: (String?) -> Unit) = transferOp(done) { it.transferReject(id) }

    fun transferCancel(id: String, done: (String?) -> Unit) = transferOp(done) { it.transferCancel(id) }

    /** 前台服务通知上的「取消」：取消所有进行中的与发出去还没人取的 */
    fun transferCancelAll(done: (String?) -> Unit) {
        val ids = board.items().filter { it.state.live && !it.awaitingUser }.map { it.id }
        transferOp(done) { h -> ids.forEach { runCatching { h.transferCancel(it) } } }
    }

    private fun transferOp(done: (String?) -> Unit, op: (MobileSyncHandle) -> Unit) {
        val h = handle
        if (h == null) {
            done(appCtx?.getString(R.string.transfer_not_running) ?: "")
            return
        }
        transferExec.execute {
            val err = try {
                op(h)
                null
            } catch (e: SyncException.Failed) {
                e.reason
            } catch (e: Throwable) {
                Log.w(TAG, "transfer op failed", e)
                e.message ?: "未知错误"
            }
            main.post { done(err) }
        }
    }

    /** 接收页要不要引擎（异步查网络期间页面已关闭则不再起） */
    private var pageWanted = false

    /** 开着的接收页数：互传记录弹层与设置里的子页可能交叠（一个的 onStop 晚于另一个的 onStart） */
    private var pageHolders = 0

    /** 接收页打开：同分享页，键盘没显示也拉起引擎。同步剪贴板没开时不起（页面用 [shareStatus] 解释原因） */
    fun transferPageOpen(context: Context) {
        val app = context.applicationContext
        val dirs = (app as WindInputApp).dataDirs
        pageHolders++
        pageWanted = true
        gateCtx = app
        appCtx = appCtx ?: app
        clipExec.execute {
            val h = handle
            val off = if (h == null) !File(dirs.localRoot, "sync/settings.toml").isFile else !clipSettings().enabled
            if (off) return@execute
            val net = queryNet(app)
            main.post {
                if (!pageWanted) return@post
                val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true
                applyGate(gate.onNetwork(net))
                applyGate(gate.onTransferPage(true, interactive))
            }
        }
    }

    /** 与 [transferPageOpen] 成对调用；最后一个接收页关了才放引擎 */
    fun transferPageClosed() {
        if (pageHolders > 0) pageHolders--
        if (pageHolders > 0) return
        pageWanted = false
        applyGate(gate.onTransferPage(false))
    }

    /**
     * 把分享来的文件（已打开的普通文件）只发给 `key` 指的设备（后台线程，最多约 8.5 秒），结果回主线程给 [cb]。
     * 已有发送在进行、或分享会话不在时返回 false 且不回调，`pfd` 仍归调用方（要自己关）；返回 true 后 `pfd` 归这里，
     * detach 后交给核心关闭。成功后列表里记一条发出的，进度与结局随核心报来；会话保活同 [sendTo]。
     */
    fun sendFile(key: String, peerName: String, pfd: ParcelFileDescriptor, name: String, size: Long, cb: (ShareFileResult) -> Unit): Boolean {
        val token = gate.tryBeginSend() ?: return false
        val h = handle
        Thread({
            val r = try {
                if (h == null) {
                    pfd.close()
                    ShareFileResult(ShareResult.NotRunning, "")
                } else {
                    h.clipSendFile(key, pfd.detachFd(), name, size.toULong())
                }
            } catch (e: Throwable) {
                Log.w(TAG, "send file failed", e)
                ShareFileResult(ShareResult.Failed, "")
            }
            main.post {
                val ok = r.result is ShareResult.Ok
                if (ok) {
                    board.onSent(r.id, name, size, peerName, System.currentTimeMillis())
                    onBoardChanged()
                }
                applyGate(gate.onSendDone(token, ok))
                cb(r)
            }
        }, "wind-share-send").start()
        return true
    }

    /** 互传收到的文件转存到下载目录并发通知（转存线程）；失败时私有文件保留并提示 */
    private fun publishReceived(app: Context, id: String, from: String, name: String, kind: Int, path: String) {
        val src = File(path)
        if (!ReceiveStore.isInside(ReceiveStore.privateDir(app), src) || !src.isFile) {
            Log.w(TAG, "transfer $id: file not in receive dir")
            return
        }
        // 任意文件按扩展名再查一次系统的 MIME 表，点开时才找得到合适的应用
        val mime = ReceiveStore.mimeFor(name, kind).let { m ->
            if (m != "application/octet-stream") m
            else android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: m
        }
        ReceiveStore.publish(app, src, name, mime).fold(
            onSuccess = { uri ->
                // 系统同名去重后名字可能变了：显示实际的
                val shown = ReceiveStore.displayName(app, uri) ?: name
                main.post {
                    if (board.setOpen(id, uri.toString(), mime)) onBoardChanged()
                    if (!ReceiveStore.notifyReceived(app, id, shown, from, uri, mime)) {
                        transferNotice(app, app.getString(R.string.transfer_received_toast, shown, ReceiveStore.locationLabel(app)), NoticeKind.MESSAGE)
                    }
                }
            },
            onFailure = { e ->
                Log.w(TAG, "transfer $id: publish failed", e)
                main.post { transferNotice(app, app.getString(R.string.transfer_publish_failed, name), NoticeKind.PROBLEM) }
            },
        )
    }

    /** 互传提示（主线程）：键盘在就走键盘的提示，否则弹系统 Toast */
    private fun transferNotice(app: Context, text: String, kind: NoticeKind) {
        val host = clipHost
        if (host != null) host.onNotice(text, kind) else Toast.makeText(app, text, Toast.LENGTH_LONG).show()
    }

    // ── 剪贴板引擎启停：判定在 ClipGate，以下全在主线程 ──

    private val gate = ClipGate()
    private val stopTimer = Runnable { applyGate(gate.onStopTimer()) }
    private val leaseTimer = Runnable { applyGate(gate.onShareLeaseTimer()) }
    /** 最近一次排的收尾轮询序号（到点时带着它去查，结果回来由 ClipGate 核对） */
    private var drainSeq = 0
    private val drainTimer = Runnable {
        val seq = drainSeq
        // 查在途份数会等同步线程回话，排在引擎启停队列里查，回主线程再判
        clipExec.execute {
            // 没有句柄才是真 0；查不出（同步线程忙、异常）为 null，闸门当作仍有在途
            val h = handle
            val n: Int? = if (h == null) 0 else try {
                h.clipSharePending()?.let { minOf(it, Int.MAX_VALUE.toUInt()).toInt() }
            } catch (e: Throwable) {
                Log.w(TAG, "share pending failed", e)
                null
            }
            main.post { applyGate(gate.onShareDrainTimer(seq, n)) }
        }
    }
    /** 分享页要不要会话（异步查网络期间页面已关闭则不再起） */
    private var shareWanted = false
    private var gateCtx: Context? = null
    /** 键盘此刻是否显示（后台查网络回来时据此决定还起不起） */
    private var keyboardUp = false
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    /** 已连上的 Wi-Fi / 以太网 → 它的网卡名 */
    private val lanNetworks = HashMap<Network, String?>()
    private var screenReceiver: BroadcastReceiver? = null
    private var starts = 0
    private var stops = 0

    /**
     * 键盘弹出（主线程）：开着「同步剪贴板」且网络合适时起局域网监听与发现；收起后 15 秒内再弹出则沿用在跑的引擎。
     * 从没进过同步设置页的用户没有设置文件：不建句柄、零开销。
     */
    fun keyboardShown(context: Context) {
        val app = context.applicationContext
        val dirs = (app as WindInputApp).dataDirs
        if (handle == null && !File(dirs.localRoot, "sync/settings.toml").isFile) return
        if (handle != null && !clipSettings().enabled) {
            // 已关：停掉可能还在跑的引擎、撤掉监听；清掉同步来的条目
            shareWanted = false
            disableAll()
            return
        }
        gateCtx = app
        keyboardUp = true
        val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true
        if (gate.watching) {
            // 网络回调挂着：网络状态由它保持最新，不再查
            applyGate(gate.onShown(interactive))
            return
        }
        // 监听没挂着：网络状态可能过时，在后台查一次（枚举网卡会阻塞），查完回主线程再判；期间键盘收起了就不起
        clipExec.execute {
            val net = queryNet(app)
            main.post {
                applyGate(gate.onNetwork(net))
                if (keyboardUp) applyGate(gate.onShown(interactive))
            }
        }
    }

    // ── 「发送到」分享会话：键盘没显示也拉起引擎；最长租期与发送后的收尾由 ClipGate 管，以下都在主线程调用 ──

    /** 分享页打开 / 续租。同步剪贴板没开或没有设置文件时不起（页面用 [shareStatus] 解释原因） */
    fun shareSessionStart(context: Context) {
        val app = context.applicationContext
        val dirs = (app as WindInputApp).dataDirs
        shareWanted = true
        gateCtx = app
        // 查文件、读设置、查网络都在后台，回主线程再判（亮屏状态此时才取，期间页面关了就不起）
        clipExec.execute {
            val h = handle
            val off = if (h == null) !File(dirs.localRoot, "sync/settings.toml").isFile else !clipSettings().enabled
            if (off) {
                main.post { if (shareWanted) disableAll() }
                return@execute
            }
            val net = queryNet(app)
            main.post {
                if (!shareWanted) return@post
                val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true
                applyGate(gate.onNetwork(net))
                applyGate(gate.onShareStart(interactive))
            }
        }
    }

    /** 分享页关闭：键盘没显示就立即停；发成功过的等对方取完再停 */
    fun shareSessionEnd() {
        shareWanted = false
        applyGate(gate.onShareEnd())
    }

    /** 分享页正在发送（UI 据此禁用发送，避免并发再发） */
    val shareBusy: Boolean get() = gate.sending

    /**
     * 空设备列表时回答「为什么」：后台读设置与密钥状态，回主线程给 [cb]。没有句柄时与引擎一样先建句柄再读；
     * 读不出来报 NotRunning，不误报「已关闭」。
     */
    fun shareStatus(context: Context, cb: (ClipGate.ShareReason) -> Unit) {
        val app = context.applicationContext
        val dirs = (app as WindInputApp).dataDirs
        clipExec.execute {
            val noSettings = handle == null && !File(dirs.localRoot, "sync/settings.toml").isFile
            val reason = try {
                val core = if (noSettings) null else CoreAccess.obtainCore(app)
                if (noSettings) {
                    Pair(false, false)
                } else if (core == null) {
                    null
                } else {
                    val h = get(app, core, dirs)
                    val enabled = SyncModel.parseForm(h.getSettings()).clip.enabled
                    val st = SyncModel.parseStatus(h.status())
                    Pair(enabled, st.hasKey || st.keyState != SyncModel.KeyState.NONE)
                }
            } catch (e: Throwable) {
                Log.w(TAG, "share status failed", e)
                null
            }
            main.post {
                cb(if (reason == null) ClipGate.ShareReason.NotRunning else gate.shareReason(reason.first, reason.second))
            }
        }
    }

    /** 分享会话在、引擎已就绪（排在引擎对齐任务之后查，回主线程给 [cb]） */
    fun shareReady(context: Context, cb: (Boolean) -> Unit) {
        shareStatus(context) { cb(it == ClipGate.ShareReason.Ok && gate.shareSession) }
    }

    /** 当前在线的同圈设备（后台取，回主线程给 [cb]）；引擎没在运行为空 */
    fun sharePeers(cb: (List<SharePeer>) -> Unit) {
        clipExec.execute {
            val peers = try {
                handle?.clipSharePeers().orEmpty()
            } catch (e: Throwable) {
                Log.w(TAG, "share peers failed", e)
                emptyList()
            }
            main.post { cb(peers) }
        }
    }

    /**
     * 只发给 `key` 指的设备（后台线程，最多约 8.5 秒），结果回主线程给 [cb]。
     * 已有发送在进行、或分享会话不在时返回 false 且不回调。成功（文字或图片）后会话保活到对方取完
     * （约每秒查一次在途份数，归零后再留 2 秒，最长到租期上限）；会话里从没成功过的失败立即结束。
     */
    fun sendTo(key: String, what: ShareContent, cb: (ShareResult) -> Unit): Boolean {
        val token = gate.tryBeginSend() ?: return false
        val h = handle
        Thread({
            val r = try {
                h?.clipSendTo(key, what) ?: ShareResult.NotRunning
            } catch (e: Throwable) {
                Log.w(TAG, "send to failed", e)
                ShareResult.Failed
            }
            main.post {
                applyGate(gate.onSendDone(token, r is ShareResult.Ok))
                cb(r)
            }
        }, "wind-share-send").start()
        return true
    }

    /** 当前网络能不能做局域网配对 / 同步（Wi-Fi、以太网或本机热点；查不了时算能） */
    fun lanAvailable(context: Context): Boolean = queryNet(context.applicationContext) != ClipGate.Net.NO_LAN

    /** 键盘收起（主线程）：15 秒后停引擎（期间再弹出就接着用） */
    fun keyboardHidden() {
        keyboardUp = false
        applyGate(gate.onHidden())
    }

    /** 输入法服务销毁（主线程）：立即停引擎、放组播锁、撤掉监听 */
    fun serviceDestroyed() {
        keyboardUp = false
        applyGate(gate.onDestroy())
    }

    private fun applyGate(effects: List<ClipGate.Effect>) {
        val app = gateCtx ?: return
        for (e in effects) {
            when (e) {
                ClipGate.Effect.Start -> { starts++; logEngine("start", starts, stops) }
                ClipGate.Effect.Stop -> { stops++; logEngine("stop", stops, starts) }
                is ClipGate.Effect.ScheduleStop -> main.postDelayed(stopTimer, e.delayMs)
                ClipGate.Effect.CancelStop -> main.removeCallbacks(stopTimer)
                is ClipGate.Effect.Watch -> if (e.on) watch(app) else unwatch(app)
                is ClipGate.Effect.ScheduleLease -> {
                    main.removeCallbacks(leaseTimer)
                    main.postDelayed(leaseTimer, e.delayMs)
                }
                ClipGate.Effect.CancelLease -> main.removeCallbacks(leaseTimer)
                is ClipGate.Effect.ScheduleDrain -> {
                    drainSeq = e.seq
                    main.removeCallbacks(drainTimer)
                    main.postDelayed(drainTimer, e.delayMs)
                }
                ClipGate.Effect.CancelDrain -> main.removeCallbacks(drainTimer)
            }
        }
        // 核心一侧的「键盘」与「分享会话」两路各自对齐到闸门现状（只在变化时入队）
        val w = gate.wants()
        if (w != lastWants) {
            lastWants = w
            reconcileEngine(app, w)
        }
    }

    /** 同步剪贴板已关（主线程）：键盘、分享会话、接收页一起收，复位 shareWanted，清掉同步来的条目 */
    private fun disableAll() {
        shareWanted = false
        pageWanted = false
        applyGate(gate.onDisabled())
        clipHost?.onClipDisabled()
    }

    private const val SWEEP_MS = 30_000L
    private const val FG_REFRESH_MS = 1_000L

    private fun logEngine(what: String, n: Int, other: Int) {
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "clip engine $what #$n (other $other)")
    }

    private var lastWants = ClipGate.Wants(false, false)

    /** 以下两个只在 [clipExec] 线程上读写：核心一侧已经知道的状态 */
    private var coreKb = false
    private var coreShare = false
    private var multicastHeld = false

    /**
     * 把核心一侧的「键盘显示」与「分享会话」对齐到 `kb` / `share`（后台队列里，先后不乱）。
     * 核心在两路任一为真时运行；先起后停，避免交接时引擎被拆掉重建。
     */
    private fun reconcileEngine(app: Context, w: ClipGate.Wants) {
        val dirs = (app as WindInputApp).dataDirs
        val kb = w.kb
        val share = w.share
        clipExec.execute {
            if (ClipGate.reconcileNoop(w, coreKb, coreShare, multicastHeld)) return@execute
            try {
                if (kb || share) {
                    val core = CoreAccess.obtainCore(app) ?: return@execute
                    val h = get(app, core, dirs)
                    ensureClipListener(h)
                    if (!SyncModel.parseForm(h.getSettings()).clip.enabled) {
                        main.post { disableAll() }
                        return@execute
                    }
                    holdMulticast(app, "clip", true)
                    multicastHeld = true
                    if (kb && !coreKb) {
                        h.clipStart()
                        coreKb = true
                    }
                    if (share && !coreShare) {
                        h.clipShareSessionStart()
                        coreShare = true
                    }
                }
                if (!kb && coreKb) {
                    handle?.clipStop()
                    coreKb = false
                }
                if (!share && coreShare) {
                    handle?.clipShareSessionEnd()
                    coreShare = false
                }
            } catch (e: Throwable) {
                // 剪贴板同步失败不能影响输入
                Log.w(TAG, "clip engine reconcile failed", e)
            } finally {
                // 两路都不要时无条件放锁：上面任何一步抛异常或早退都不能漏放
                if (!kb && !share && multicastHeld) {
                    multicastHeld = false
                    holdMulticast(app, "clip", false)
                }
            }
        }
    }

    /** 当前网络合不合适：任一已连上的网络是 Wi-Fi 或以太网。需要 ACCESS_NETWORK_STATE；查不了时不拦 */
    private fun queryNet(app: Context, skipIface: String? = null): ClipGate.Net = try {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val nets = cm?.allNetworks?.mapNotNull { n -> cm.getNetworkCapabilities(n)?.let(::transportsOf) }
        ClipGate.netOf(nets, localIfaces(skipIface))
    } catch (e: Throwable) {
        Log.w(TAG, "network query failed", e)
        ClipGate.Net.UNKNOWN
    }

    /** 本机网卡（看热点 / USB 共享）；`skip` 是刚断开的那块（地址可能还没撤） */
    private fun localIfaces(skip: String?): List<ClipGate.Iface> = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.name != skip }
            .map { i ->
                ClipGate.Iface(
                    i.name,
                    i.isUp,
                    i.inetAddresses.toList().any { a -> a is Inet4Address && ClipGate.isPrivateV4(a.address) },
                )
            }
    } catch (e: Throwable) {
        emptyList()
    }

    private fun transportsOf(c: NetworkCapabilities): Set<ClipGate.Transport> = buildSet {
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(ClipGate.Transport.WIFI)
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add(ClipGate.Transport.ETHERNET)
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(ClipGate.Transport.CELLULAR)
        if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add(ClipGate.Transport.VPN)
        if (isEmpty()) add(ClipGate.Transport.OTHER)
    }

    /** 挂上网络回调（只认 Wi-Fi / 以太网，不要求能上互联网）与亮屏 / 熄屏广播，回调都在主线程 */
    private fun watch(app: Context) {
        if (netCallback == null) {
            try {
                val cm = app.getSystemService(ConnectivityManager::class.java)
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        lanNetworks[network] = cm?.getLinkProperties(network)?.interfaceName
                        applyGate(gate.onNetwork(ClipGate.Net.LAN))
                    }

                    override fun onLost(network: Network) {
                        val iface = lanNetworks.remove(network)
                        if (lanNetworks.isNotEmpty()) return
                        // 还可能开着热点：后台重查（排除刚断的那块网卡），回主线程再判
                        clipExec.execute {
                            val net = queryNet(app, skipIface = iface)
                            main.post { if (lanNetworks.isEmpty()) applyGate(gate.onNetwork(net)) }
                        }
                    }
                }
                cm?.registerNetworkCallback(req, cb, main)
                netCallback = cb.takeIf { cm != null }
            } catch (e: Throwable) {
                Log.w(TAG, "network callback failed", e)
            }
        }
        if (screenReceiver == null) {
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    when (i.action) {
                        Intent.ACTION_SCREEN_OFF -> applyGate(gate.onScreen(false))
                        Intent.ACTION_SCREEN_ON -> applyGate(gate.onScreen(true))
                    }
                }
            }
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            try {
                ContextCompat.registerReceiver(app, r, f, ContextCompat.RECEIVER_NOT_EXPORTED)
                screenReceiver = r
            } catch (e: Throwable) {
                Log.w(TAG, "screen receiver failed", e)
            }
        }
    }

    private fun unwatch(app: Context) {
        netCallback?.let { cb ->
            try {
                app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
            } catch (e: Throwable) {
                Log.w(TAG, "unregister network callback failed", e)
            }
        }
        netCallback = null
        lanNetworks.clear()
        screenReceiver?.let { r -> runCatching { app.unregisterReceiver(r) } }
        screenReceiver = null
    }

    /** 本机复制（主线程，来自 [ClipboardStore.onCopied]）。引擎没在运行时核心忽略；没有句柄则不建 */
    fun onLocalCopy(text: String, sensitive: Boolean) {
        val h = handle ?: return
        try {
            h.onLocalCopy(text, sensitive)
        } catch (e: Throwable) {
            Log.w(TAG, "clip copy failed", e)
        }
    }

    /**
     * 按「设备互联」与「文件互传」开关（二者都开）对齐分享菜单里的「发送到（清风）」入口（后台线程调用）。
     * 没有设置文件就是从没开过：不载核心、直接关；读不出设置时保持原状，免得误关。
     */
    fun alignShareEntry(context: Context) {
        val app = context.applicationContext
        val dirs = (app as WindInputApp).dataDirs
        val enabled = if (handle == null && !File(dirs.localRoot, "sync/settings.toml").isFile) {
            false
        } else {
            try {
                val core = CoreAccess.obtainCore(app) ?: return
                SyncModel.parseForm(get(app, core, dirs).getSettings()).clip.let { it.enabled && it.files }
            } catch (e: Throwable) {
                Log.w(TAG, "align share entry failed", e)
                return
            }
        }
        TransferFeature.applyComponents(app, enabled)
    }

    /** 开着「同步剪贴板」与「同步图片」（读设置内存副本，开销可忽略）。没有句柄为 false */
    fun imagesEnabled(): Boolean = clipSettings().let { it.enabled && it.images }

    /** 剪贴板同步设置（读核心里的内存副本）；没有句柄或读不出为缺省 */
    internal fun clipSettings(): SyncModel.Clip = try {
        handle?.let { h -> SyncModel.parseForm(h.getSettings()).clip } ?: SyncModel.Clip()
    } catch (e: Throwable) {
        SyncModel.Clip()
    }

    /** 本机复制了图片（PNG，不超过设置的单张上限；IO 线程调用）。引擎没在运行时核心忽略 */
    fun onLocalImage(png: ByteArray) {
        val h = handle ?: return
        try {
            h.onLocalImageCopy(png)
        } catch (e: Throwable) {
            Log.w(TAG, "clip image copy failed", e)
        }
    }

    /**
     * 用户点选了同步来的图片：后台线程向来源设备取原图（成功后经 [ClipHost.writeImage] 交回），
     * 完成后在主线程回调 `done(错误原因或 null)`。
     */
    fun fetchImage(id: String, done: (String?) -> Unit) {
        val h = handle ?: return done("剪贴板同步没有运行")
        Thread({
            val err = try {
                h.fetchImage(id)
                null
            } catch (e: SyncException.Failed) {
                e.reason
            } catch (e: Throwable) {
                Log.w(TAG, "fetch image failed", e)
                e.message ?: "未知错误"
            }
            main.post { done(err) }
        }, "wind-clip-fetch").start()
    }

    /**
     * 持有 / 放开 Wi-Fi 组播锁。`who` 区分持有方（键盘显示期间的剪贴板、设置页的配对框），都放开才释放。
     * 拿不到 WifiManager（没有 Wi-Fi 的设备）时什么都不做。
     */
    @Synchronized
    fun holdMulticast(context: Context, who: String, on: Boolean) {
        if (on) multicastHolders += who else multicastHolders -= who
        try {
            if (multicastHolders.isNotEmpty()) {
                val lock = multicastLock ?: (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                    ?.createMulticastLock("windinput-clip")
                    ?.apply { setReferenceCounted(false) }
                    ?.also { multicastLock = it }
                if (lock != null && !lock.isHeld) lock.acquire()
            } else {
                multicastLock?.takeIf { it.isHeld }?.release()
            }
        } catch (e: Throwable) {
            Log.w(TAG, "multicast lock failed", e)
        }
    }

    /**
     * 键盘弹出时调用：距上次同步满同步间隔（设置里的分钟数）则后台起一轮同步。自己切后台线程，不阻塞调用方（主线程）；
     * 上一次调用还没返回时直接略过。
     */
    fun syncIfDue(context: Context) {
        val dirs = (context.applicationContext as WindInputApp).dataDirs
        // 从没进过同步设置页的用户没有设置文件：不建句柄、不起线程，零开销
        if (handle == null && !File(dirs.localRoot, "sync/settings.toml").isFile) return
        if (!kicking.compareAndSet(false, true)) return
        Thread({
            try {
                // 核心可能还在构造：取用会等它（同一把单例锁），所以必须在后台线程
                val core = CoreAccess.obtainCore(context) ?: return@Thread
                val h = get(context, core, dirs)
                h.syncIfDue(SyncModel.intervalSecs(h.getSettings()))
            } catch (_: Throwable) {
                // 同步失败不能影响输入
            } finally {
                kicking.set(false)
            }
        }, "wind-sync-kick").start()
    }
}
