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
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.windinput.ime.WindInputApp
import com.windinput.ime.settings.CoreAccess
import com.windinput.ime.settings.SyncModel
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import uniffi.wind_android.ClipListener
import uniffi.wind_android.MobileSyncHandle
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
 * 设置页的配对窗口 / 加入框开着时也持有（[holdMulticast]）。不用 WakeLock、闹钟或前台服务。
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

        /** 一句提示（主线程），不含内容 */
        fun onNotice(text: String)

        /** 「同步剪贴板」已关（主线程）：清掉同步来的条目 */
        fun onClipDisabled() {}
    }

    @Volatile
    private var clipHost: ClipHost? = null
    private val clipListenerSet = AtomicBoolean(false)
    private val main = Handler(Looper.getMainLooper())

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
        return MobileSyncHandle(core, dirs.userRoot.absolutePath, dirs.localRoot.absolutePath, name, model)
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
                main.post { clipHost?.onNotice(text) }
            }
        })
    }

    // ── 剪贴板引擎启停：判定在 ClipGate，以下全在主线程 ──

    private val gate = ClipGate()
    private val stopTimer = Runnable { applyGate(gate.onStopTimer()) }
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
            applyGate(gate.onDestroy())
            clipHost?.onClipDisabled()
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
                ClipGate.Effect.Start -> startEngine(app)
                ClipGate.Effect.Stop -> stopEngine(app)
                is ClipGate.Effect.ScheduleStop -> main.postDelayed(stopTimer, e.delayMs)
                ClipGate.Effect.CancelStop -> main.removeCallbacks(stopTimer)
                is ClipGate.Effect.Watch -> if (e.on) watch(app) else unwatch(app)
            }
        }
    }

    /** 起引擎：实际工作在后台队列里，排在前面的停止之后 */
    private fun startEngine(app: Context) {
        starts++
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "clip engine start #$starts (stops $stops)")
        val dirs = (app as WindInputApp).dataDirs
        clipExec.execute {
            try {
                val core = CoreAccess.obtainCore(app) ?: return@execute
                val h = get(app, core, dirs)
                ensureClipListener(h)
                if (!SyncModel.parseForm(h.getSettings()).clip.enabled) {
                    main.post { clipHost?.onClipDisabled() }
                    return@execute
                }
                holdMulticast(app, "clip", true)
                h.clipStart()
            } catch (e: Throwable) {
                // 剪贴板同步失败不能影响输入
                Log.w(TAG, "clip start failed", e)
            }
        }
    }

    /** 停引擎、放组播锁。没起过就什么都不做 */
    private fun stopEngine(app: Context) {
        stops++
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "clip engine stop #$stops (starts $starts)")
        clipExec.execute {
            try {
                handle?.clipStop()
            } catch (e: Throwable) {
                Log.w(TAG, "clip stop failed", e)
            }
            holdMulticast(app, "clip", false)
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
