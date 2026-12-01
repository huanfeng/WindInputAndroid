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
class ClipGate(private val stopDelayMs: Long = STOP_DELAY_MS) {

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
    }

    var shown = false
        private set
    var running = false
        private set
    private var screenOn = true
    private var net = Net.UNKNOWN
    private var stopPending = false
    /** 网络与熄屏监听挂着（挂着时网络状态由回调保持最新，没挂时调用方应先查一次再 [onShown]） */
    var watching = false
        private set

    private val wanted get() = shown && screenOn && net != Net.NO_LAN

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
        if (running && !stopPending) {
            stopPending = true
            out += Effect.ScheduleStop(stopDelayMs)
        }
        return out + settle()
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
        val out = settle(immediate = true)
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
        val watch = shown || running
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
