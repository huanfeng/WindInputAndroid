package com.windinput.ime.core

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.windinput.ime.WindInputApp
import com.windinput.ime.settings.CoreAccess
import com.windinput.ime.settings.SyncModel
import java.io.File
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
 * 局域网剪贴板同步（设计 docs/design/sync-clipboard.md §5.3，主仓）：引擎在核心里，只在键盘显示期间运行
 * （[clipStart] / [clipStop]）；期间持有 Wi-Fi 组播锁（不持有时多数机型的 Wi-Fi 会滤掉 mDNS 组播包）。
 * 设置页的配对窗口 / 加入框开着时也持有（[holdMulticast]）。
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

    /**
     * 键盘弹出：开着「同步剪贴板」时起局域网监听与发现。主线程调用，实际工作在后台队列里。
     * 从没进过同步设置页的用户没有设置文件：不建句柄、零开销。
     */
    fun clipStart(context: Context) {
        val dirs = (context.applicationContext as WindInputApp).dataDirs
        if (handle == null && !File(dirs.localRoot, "sync/settings.toml").isFile) return
        val app = context.applicationContext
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

    /** 键盘收起：停局域网监听、放组播锁。没起过就什么都不做 */
    fun clipStop(context: Context) {
        val app = context.applicationContext
        clipExec.execute {
            try {
                handle?.clipStop()
            } catch (e: Throwable) {
                Log.w(TAG, "clip stop failed", e)
            }
            holdMulticast(app, "clip", false)
        }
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
