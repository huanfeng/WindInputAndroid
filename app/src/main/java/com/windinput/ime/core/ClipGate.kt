package com.windinput.ime.core

/**
 * 局域网剪贴板引擎该不该跑（纯逻辑，主线程上用；接线见 [SyncHub]）。
 *
 * 引擎只在「键盘显示 + 亮屏 + 连着 Wi-Fi、以太网或开着热点」时运行。键盘收起后延迟 [stopDelayMs] 才真停：切应用、
 * 换输入框时键盘收起又弹出，不必每次拆掉重建监听与 mDNS；延迟内再弹出就接着用。熄屏、输入法服务销毁、
 * 网络换成移动数据时立即停。每个事件返回要做的动作，调用方按序执行。
 *
 * 网络与熄屏的监听只在「键盘显示中或引擎还在跑」时挂着（[Effect.Watch]），其余时间零开销。
 */
class ClipGate(
    private val stopDelayMs: Long = STOP_DELAY_MS,
    private val shareLeaseMs: Long = SHARE_LEASE_MS,
    private val shareGraceMs: Long = SHARE_GRACE_MS,
    /** 单调毫秒时钟（测试注入） */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {

    /** 分享页「为什么没有设备列表」的原因，按优先级给出第一个不满足的条件 */
    enum class ShareReason { Ok, NoLan, SyncClipDisabled, NoKey, NotRunning }

    /** 当前网络对局域网同步合不合适 */
    enum class Net {
        /** 有已连上的 Wi-Fi 或以太网 */
        LAN,
        /** 只有移动数据、VPN 之类，或没有网络 */
        NO_LAN,
        /** 查不了（没有权限、系统服务拿不到）：不拦 */
        UNKNOWN,
    }

    /** 本机网卡（由 java.net.NetworkInterface 换算）：名字、是否 up、是否带私网 IPv4 */
    data class Iface(val name: String, val up: Boolean, val privateV4: Boolean)

    /** 网络的传输类型（由 NetworkCapabilities 换算，纯逻辑不碰 Android 类） */
    enum class Transport { WIFI, ETHERNET, CELLULAR, VPN, OTHER }

    sealed interface Effect {
        /** 起引擎（并持有组播锁） */
        data object Start : Effect
        /** 停引擎（并放开组播锁） */
        data object Stop : Effect
        /** [delayMs] 后回调 [onStopTimer] */
        data class ScheduleStop(val delayMs: Long) : Effect
        /** 撤掉还没到点的 [ScheduleStop] */
        data object CancelStop : Effect
        /** 挂上（true）/ 撤掉（false）网络与熄屏监听 */
        data class Watch(val on: Boolean) : Effect
        /** [delayMs] 后回调 [onShareLeaseTimer]（先撤掉旧的，即续租） */
        data class ScheduleLease(val delayMs: Long) : Effect
        data object CancelLease : Effect
        /** [delayMs] 后回调 [onShareGraceTimer] */
        data class ScheduleGrace(val delayMs: Long) : Effect
        data object CancelGrace : Effect
    }

    var shown = false
        private set
    var running = false
        private set
    private var screenOn = true
    private var net = Net.UNKNOWN
    /** 键盘收起后的延迟停止排着 */
    var stopPending = false
        private set
    /** 网络与熄屏监听挂着（挂着时网络状态由回调保持最新，没挂时调用方应先查一次再 [onShown]） */
    var watching = false
        private set

    /** 「发送到」页打开中（可与键盘显示叠加） */
    var shareSession = false
        private set
    private var leaseDeadline = 0L
    private var leasePending = false
    private var gracePending = false
    /** 一次发送正在进行（同一会话不得并发再发，UI 据此禁用按钮） */
    var sending = false
        private set

    private val wanted get() = (shown || shareSession) && screenOn && net != Net.NO_LAN

    /**
     * 键盘弹出。`interactive` 是此刻屏幕是否可交互（调用方先查好再传）：熄屏期间监听可能已撤掉、收不到亮屏广播，
     * 亮屏状态以这里为准；不可交互（锁屏界面等）时不起，免得白起一次再停。
     */
    fun onShown(interactive: Boolean = true): List<Effect> {
        shown = true
        screenOn = interactive
        return settle()
    }

    /** 键盘收起：引擎在跑就延迟停 */
    fun onHidden(): List<Effect> {
        shown = false
        val out = mutableListOf<Effect>()
        if (running && !stopPending && !shareSession) {
            stopPending = true
            out += Effect.ScheduleStop(stopDelayMs)
        }
        return out + settle()
    }

    /**
     * 「发送到」页打开或续租（`interactive` 同 [onShown]）。会话最长 [SHARE_LEASE_MS]，到期强制结束，
     * 防页面被杀后会话泄漏；宽限期内再开则取消延迟结束。
     */
    fun onShareStart(interactive: Boolean = true): List<Effect> {
        val out = mutableListOf<Effect>()
        shareSession = true
        screenOn = interactive
        leaseDeadline = clock() + shareLeaseMs
        leasePending = true
        out += Effect.ScheduleLease(shareLeaseMs)
        if (gracePending) {
            gracePending = false
            out += Effect.CancelGrace
        }
        return out + settle()
    }

    /** 「发送到」页关闭：键盘没显示就立即停（无去抖）；图片宽限期内不理会，等宽限到点 */
    fun onShareEnd(): List<Effect> {
        if (gracePending) return emptyList()
        return endShare()
    }

    private fun endShare(): List<Effect> {
        val out = mutableListOf<Effect>()
        shareSession = false
        if (leasePending) {
            leasePending = false
            out += Effect.CancelLease
        }
        if (gracePending) {
            gracePending = false
            out += Effect.CancelGrace
        }
        return out + settle()
    }

    /** 租期到点：没被续租就强制结束 */
    fun onShareLeaseTimer(): List<Effect> {
        if (!shareSession || !leasePending || clock() < leaseDeadline) return emptyList()
        leasePending = false
        gracePending = false
        return endShare()
    }

    /** 图片发出后的宽限到点 */
    fun onShareGraceTimer(): List<Effect> {
        if (!gracePending) return emptyList()
        gracePending = false
        return endShare()
    }

    /** 要开始一次发送：已有发送在进行、或没有会话时返回 false */
    fun tryBeginSend(): Boolean {
        if (sending || !shareSession) return false
        sending = true
        return true
    }

    /**
     * 一次发送结束。文本成功、失败立即结束会话；图片成功留 [SHARE_GRACE_MS] 宽限
     * （对端要回来取原图）。会话已不在时只清忙标记。
     */
    fun onSendDone(image: Boolean, ok: Boolean): List<Effect> {
        sending = false
        if (!shareSession) return emptyList()
        if (ok && image) {
            if (gracePending) return emptyList()
            gracePending = true
            return listOf(Effect.ScheduleGrace(shareGraceMs))
        }
        return endShare()
    }

    /** 分享页空列表时的原因；`clipEnabled`、`hasKey` 由调用方读设置与状态传入 */
    fun shareReason(clipEnabled: Boolean, hasKey: Boolean): ShareReason = when {
        net == Net.NO_LAN -> ShareReason.NoLan
        !clipEnabled -> ShareReason.SyncClipDisabled
        !hasKey -> ShareReason.NoKey
        !running -> ShareReason.NotRunning
        else -> ShareReason.Ok
    }

    /** 延迟停止到点 */
    fun onStopTimer(): List<Effect> {
        if (!stopPending) return emptyList()
        stopPending = false
        return settle()
    }

    /** 亮屏 / 熄屏 */
    fun onScreen(on: Boolean): List<Effect> {
        screenOn = on
        return settle()
    }

    /** 网络变了 */
    fun onNetwork(n: Net): List<Effect> {
        net = n
        return settle()
    }

    /** 输入法服务销毁（或同步剪贴板已关）：不等延迟，立即停，撤掉监听 */
    fun onDestroy(): List<Effect> {
        shown = false
        val out = endShare() + settle(immediate = true)
        // 判定对象随进程常驻：亮屏状态复位，下次弹出时再定
        screenOn = true
        return out
    }

    /**
     * 按现状收拢：该跑没跑就起、撤掉多余的延迟停止；不该跑时，键盘刚收起的等延迟，其余（熄屏、销毁、没有局域网）立即停。
     */
    private fun settle(immediate: Boolean = false): List<Effect> {
        val out = mutableListOf<Effect>()
        if (wanted) {
            if (stopPending) {
                stopPending = false
                out += Effect.CancelStop
            }
            if (!running) {
                running = true
                out += Effect.Start
            }
        } else if (running && (immediate || !(stopPending && screenOn && net != Net.NO_LAN))) {
            if (stopPending) {
                stopPending = false
                out += Effect.CancelStop
            }
            running = false
            out += Effect.Stop
        }
        val watch = shown || shareSession || running
        if (watch != watching) {
            watching = watch
            out += Effect.Watch(watch)
        }
        return out
    }

    companion object {
        /** 私网 IPv4（10/8、172.16/12、192.168/16）；不是 4 字节的不算 */
        fun isPrivateV4(addr: ByteArray): Boolean {
            if (addr.size != 4) return false
            val a = addr[0].toInt() and 0xff
            val b = addr[1].toInt() and 0xff
            return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        }

        /** 热点 / USB 共享 / 有线常见的网卡名前缀；移动数据、VPN、Wi-Fi 直连的名字不在其中 */
        private val TETHER_PREFIXES = listOf("ap", "swlan", "wlan", "rndis", "usb", "eth")

        /** 这块网卡算不算局域网：名字像热点 / 共享 / 有线，up，且带私网 IPv4 */
        fun isLanIface(i: Iface): Boolean =
            i.up && i.privateV4 && TETHER_PREFIXES.any { i.name.lowercase().startsWith(it) }

        /** 键盘收起后多久停引擎 */
        const val STOP_DELAY_MS = 15_000L

        /** 分享会话最长租期 */
        const val SHARE_LEASE_MS = 5 * 60_000L

        /** 图片发出后引擎多留多久（对端取原图） */
        const val SHARE_GRACE_MS = 20_000L

        /**
         * 局域网同步合不合适：任一已连上的网络是 Wi-Fi 或以太网（VPN 叠在 Wi-Fi 上时 Wi-Fi 那个网络照样在列表里），
         * 或本机开着热点 / USB 共享（这时网络列表里只有蜂窝，看网卡 [isLanIface]）。`networks` 为 null 表示查不了。
         */
        fun netOf(networks: List<Set<Transport>>?, ifaces: List<Iface> = emptyList()): Net = when {
            networks == null -> Net.UNKNOWN
            networks.any { Transport.WIFI in it || Transport.ETHERNET in it } -> Net.LAN
            ifaces.any(::isLanIface) -> Net.LAN
            else -> Net.NO_LAN
        }
    }
}
