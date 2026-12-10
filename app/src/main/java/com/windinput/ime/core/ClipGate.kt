package com.windinput.ime.core

/**
 * 局域网剪贴板引擎该不该跑（纯逻辑，主线程上用；接线见 [SyncHub]）。
 *
 * 引擎只在「键盘显示 + 亮屏 + 连着 Wi-Fi、以太网或开着热点」时运行。键盘收起后延迟 [stopDelayMs] 才真停：切应用、
 * 换输入框时键盘收起又弹出，不必每次拆掉重建监听与 mDNS；延迟内再弹出就接着用。熄屏、输入法服务销毁、
 * 网络换成移动数据时立即停。每个事件返回要做的动作，调用方按序执行。
 *
 * 网络与熄屏的监听只在「键盘显示中或引擎还在跑」时挂着（[Effect.Watch]），其余时间零开销。
 *
 * 互传文件（开关 any-file）另有两路：接收页开着（[onTransferPage]，同分享页，要亮屏）与有传输没结束
 * （[onTransferHold]：待确认或进行中，熄屏也不停，由前台服务保活进程）。两路都按分享会话交给核心。
 */
class ClipGate(
    private val stopDelayMs: Long = STOP_DELAY_MS,
    private val shareLeaseMs: Long = SHARE_LEASE_MS,
    private val sharePollMs: Long = SHARE_POLL_MS,
    private val shareTailMs: Long = SHARE_TAIL_MS,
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
        /** [delayMs] 后查在途份数，带 `seq` 回调 [onShareDrainTimer]（先撤掉旧的） */
        data class ScheduleDrain(val delayMs: Long, val seq: Int) : Effect
        data object CancelDrain : Effect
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
    /** 收尾轮询排着：成功发出后等对方取完（在途份数归零）再多留 [SHARE_TAIL_MS] */
    private var draining = false
    /** 本会话有过成功的发送：页面关闭时先收尾再结束 */
    private var drainArmed = false
    /** 在途份数从何时起为 0；有在途或又发成功一份时清空 */
    private var zeroSince: Long? = null
    /** 收尾轮询的序号：迟到的旧轮询结果不算数 */
    private var drainSeq = 0
    private var generation = 0
    /** 一次发送正在进行（同一会话不得并发再发，UI 据此禁用按钮） */
    var sending = false
        private set

    /** 接收页开着 */
    var transferPage = false
        private set
    /** 有互传没结束（待确认或进行中） */
    var transferHold = false
        private set

    private val wanted get() =
        ((shown || shareSession || transferPage) && screenOn || transferHold) && net != Net.NO_LAN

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
        if (running && !stopPending && !shareSession && !transferPage && !transferHold) {
            stopPending = true
            out += Effect.ScheduleStop(stopDelayMs)
        }
        return out + settle()
    }

    /**
     * 「发送到」页打开或续租（`interactive` 同 [onShown]）。会话最长 [SHARE_LEASE_MS]，到期强制结束，
     * 防页面被杀后会话泄漏；收尾中再开则停掉收尾轮询（再离开时重新收尾）。
     */
    fun onShareStart(interactive: Boolean = true): List<Effect> {
        val out = mutableListOf<Effect>()
        shareSession = true
        screenOn = interactive
        leaseDeadline = clock() + shareLeaseMs
        leasePending = true
        out += Effect.ScheduleLease(shareLeaseMs)
        if (draining) {
            draining = false
            out += Effect.CancelDrain
        }
        return out + settle()
    }

    /**
     * 「发送到」页关闭：键盘没显示就立即停（无去抖）。发送进行中不收（等 [onSendDone] 决定）；
     * 收尾中照旧收尾；本会话发成功过则先收尾（对方可能还在取）。
     */
    fun onShareEnd(): List<Effect> {
        if (!shareSession || draining || sending) return emptyList()
        if (drainArmed) return startDrain()
        return endShare()
    }

    private fun startDrain(): List<Effect> {
        draining = true
        drainSeq++
        return listOf(Effect.ScheduleDrain(sharePollMs, drainSeq))
    }

    private fun endShare(): List<Effect> {
        val out = mutableListOf<Effect>()
        shareSession = false
        // 在途发送作废：新会话不受旧发送完成回调影响
        sending = false
        generation++
        drainArmed = false
        zeroSince = null
        if (leasePending) {
            leasePending = false
            out += Effect.CancelLease
        }
        if (draining) {
            draining = false
            out += Effect.CancelDrain
        }
        return out + settle()
    }

    /** 租期到点：没被续租就强制结束；到早了（续租过）补排剩余时间 */
    fun onShareLeaseTimer(): List<Effect> {
        if (!shareSession || !leasePending) return emptyList()
        val left = leaseDeadline - clock()
        if (left > 0) return listOf(Effect.ScheduleLease(left))
        // 发送进行中不收，由 onSendDone 判（那时租期仍过期就收）
        if (sending) return emptyList()
        return endShare()
    }

    /**
     * 收尾轮询到点，`pending` 是此刻「发送到」在途份数（调用方查好；null 为查不出，当作仍有在途）。
     * 在途就接着轮询；归零满 [SHARE_TAIL_MS] 才收；
     * 租期（发送时续过）到了强制收。发送进行中不收，交给 [onSendDone]。`seq` 不是最新一次排程的则忽略。
     */
    fun onShareDrainTimer(seq: Int, pending: Int?): List<Effect> {
        if (!draining || seq != drainSeq) return emptyList()
        draining = false
        if (sending) return emptyList()
        val now = clock()
        if (now >= leaseDeadline) return endShare()
        if (pending == null || pending > 0) {
            zeroSince = null
            return startDrain()
        }
        val since = zeroSince ?: now.also { zeroSince = it }
        if (now - since >= shareTailMs) return endShare()
        return startDrain()
    }

    /** 要开始一次发送：已有发送在进行、或没有会话时返回 null；否则返回会话代数，交回 [onSendDone] */
    fun tryBeginSend(): Int? {
        if (sending || !shareSession) return null
        sending = true
        // 发送期间视为续租
        leaseDeadline = clock() + shareLeaseMs
        return generation
    }

    /**
     * 一次发送结束（`token` 是 [tryBeginSend] 给的代数，会话已换过则忽略）。成功（文字或图片）进入收尾：
     * 对方取完正文前引擎不能停，见 [onShareDrainTimer]；多张连发每张成功都重新计。失败时本会话没有
     * 成功过就立即结束，成功过（前面的可能还在取）则收尾。发送期间页面已关闭的也在这里收口。
     */
    fun onSendDone(token: Int, ok: Boolean): List<Effect> {
        if (token != generation || !shareSession) return emptyList()
        sending = false
        // 发送中租期到点没收，这里补收
        if (clock() >= leaseDeadline) return endShare()
        if (ok) {
            drainArmed = true
            zeroSince = null
        }
        if (!drainArmed) return endShare()
        val out = mutableListOf<Effect>()
        if (draining) out += Effect.CancelDrain
        return out + startDrain()
    }

    /** 接收页打开 / 关闭（`interactive` 同 [onShown]）。关闭后没有别的理由就立即停 */
    fun onTransferPage(open: Boolean, interactive: Boolean = true): List<Effect> {
        transferPage = open
        if (open) screenOn = interactive
        return settle()
    }

    /** 有没有互传没结束：有就保持引擎（熄屏也不停）；都结束了没有别的理由就立即停 */
    fun onTransferHold(hold: Boolean): List<Effect> {
        if (hold == transferHold) return emptyList()
        transferHold = hold
        return settle()
    }

    /** 核心一侧两路的期望：键盘（含延迟停止排着）与分享会话（含接收页与互传保活） */
    data class Wants(val kb: Boolean, val share: Boolean)

    fun wants() = Wants(running && (shown || stopPending), running && (shareSession || transferPage || transferHold))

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

    /** 输入法服务销毁：不等延迟，键盘一路立即收。分享会话属于页面，不动 */
    fun onDestroy(): List<Effect> {
        shown = false
        val out = settle(immediate = true)
        // 判定对象随进程常驻：亮屏状态复位，下次弹出时再定
        if (!shareSession) screenOn = true
        return out
    }

    /** 同步剪贴板已关：键盘、分享会话、接收页与互传保活一起收，撤掉监听 */
    fun onDisabled(): List<Effect> {
        shown = false
        transferPage = false
        transferHold = false
        val out = endShare() + settle(immediate = true)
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
        val watch = shown || shareSession || transferPage || transferHold || running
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

        /** 核心一侧已对齐且没有组播锁要放：本次对齐什么都不用做 */
        fun reconcileNoop(w: Wants, coreKb: Boolean, coreShare: Boolean, multicastHeld: Boolean): Boolean =
            w.kb == coreKb && w.share == coreShare && (w.kb || w.share || !multicastHeld)

        /** 键盘收起后多久停引擎 */
        const val STOP_DELAY_MS = 15_000L

        /** 分享会话最长租期 */
        const val SHARE_LEASE_MS = 5 * 60_000L

        /** 成功发出后多久查一次在途份数 */
        const val SHARE_POLL_MS = 1_000L

        /** 在途归零后引擎再留多久（让对方写完记录） */
        const val SHARE_TAIL_MS = 2_000L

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
