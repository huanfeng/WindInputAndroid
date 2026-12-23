package com.windinput.ime.settings

import com.windinput.ime.settings.SyncModel.Form
import com.windinput.ime.settings.SyncModel.KeyState
import com.windinput.ime.settings.SyncModel.Step
import org.json.JSONException
import org.json.JSONObject

/**
 * 同步页「设备互联」组（设备互联 / 同步剪贴板 / 文件互传三张卡）的纯逻辑：与电脑版设置端同一套语义与文案（wind-setting `pages/sync/clip.rs`），
 * 差别只在手机只有键盘弹出期间收发（引擎由输入法服务按键盘显隐启停，见 SyncHub），
 * 所以设置页不列「附近设备」——停在设置页时键盘是收起的，列出来永远是空的。
 */
internal object ClipSyncModel {
    /** 只有移动数据时打开配对框的提示 */
    const val NO_LAN_PAIR = "当前没有连接 Wi-Fi、以太网，也没有开热点，无法在局域网里配对"


    /** 总开关（`clip.enabled`）：管引擎、发现、配对 */
    const val HUB_TITLE = "设备互联"
    const val HUB_DESC = "同步剪贴板、互传文件"
    /** 总开关的 ⓘ：关闭后果与收发范围（原卡底灰字） */
    const val HUB_INFO = "在你的设备之间同步剪贴板、互传文件；关闭后「同步剪贴板」与「文件互传」都停止工作。" +
        "只在同一局域网内、键盘弹出期间收发（键盘收起时复制的先留 10 分钟，下次弹出时发出）；不同网段的设备不会互相同步。"
    /** 子开关（`clip.text`）：文字与图片的收发 */
    const val TEXT_TITLE = "同步剪贴板"
    const val TEXT_DESC = "同步复制的文字与图片"
    /** 子开关（`clip.files`）：文件互传，含系统分享菜单「发送到」 */
    const val FILES_TITLE = "文件互传"
    const val FILES_DESC = "收发文件与图片"
    const val FILES_INFO = "接收的文件存到下载目录；系统分享菜单里的「发送到」也随它开关。" +
        "系统可能清理后台的输入法；请把清风设为当前输入法并允许后台运行，否则 PC 可能发不过来。"
    /** 点收文件通知打开什么（`ui.android.receive_open`，选项见 ReceiveOpen.LABELS） */
    const val RECEIVE_OPEN = "点通知打开"
    const val RECEIVE_OPEN_INFO = "选「所在目录」会用文件管理器打开接收目录，不同类型的文件打开方式不统一时更省事；" +
        "选「文件」直接用相关应用打开。没有可用的文件管理器时会自动改为打开文件。"
    /** 通知不可用时文件互传卡的一行（整行去系统通知设置） */
    const val FILES_NOTIFY_OFF = "通知已关闭"
    const val FILES_NOTIFY_OFF_DESC = "收到文件时不会提醒"
    /** 文件互传卡进「互传记录」子页的一行 */
    const val TRANSFER_DESC = "确认待接收的文件、查看进度"
    const val INTRO_CONFIRM = "打开设备互联"
    const val AUTO_WRITE = "自动写入剪贴板"
    const val AUTO_WRITE_DESC = "收到后直接写入"
    const val AUTO_WRITE_INFO = "关闭时，收到的内容在键盘的剪贴板面板里取用，不改动本机剪贴板。"
    const val IMAGES = "同步图片"
    const val IMAGES_DESC = "同步复制的图片"
    const val IMAGES_INFO = "仅同一局域网内；单张上限在「更多选项」里设。"
    const val NOTIFY = "收到时提示"
    const val NOTIFY_DESC = "完整说明怎么取用，简短只说来源"
    /** 同步剪贴板卡进「更多选项」子页的一行（标题即 [SyncFlow.CLIP_OPTIONS]） */
    const val ADVANCED_DESC = "收到时提示、图片上限"
    const val IMAGE_MAX = "单张图片上限"
    const val IMAGE_MAX_HINT = "仅同一局域网内同步；大图传输较慢；手机端最多 50 MB"
    const val PAIR = "设备配对"
    const val PAIR_DESC = "配对新设备，或加入别的互通圈"
    /** 设备配对页顶部的说明 */
    const val PAIR_LEAD = "配对后，设备间可同步剪贴板、互传文件"
    const val PAIR_LEAD_INFO = "配对就是让两台设备用上同一把同步密钥。在一台设备上「添加设备」显示配对码，" +
        "另一台在「附近的设备」里选中它并输入配对码；两台设备需在同一局域网。"
    const val ADD_DEVICE_DESC = "在本机显示配对码"
    const val NEARBY = "附近的设备"
    const val NEARBY_EMPTY = "请在对方设备上打开「添加设备」"
    /** C 态「附近的设备」一组换成的一行 */
    const val JOIN_LOCKED_TITLE = "不能加入其他设备"
    /** C 态「加入设备」灰掉时，行说明换成这句（原因 + 办法） */
    const val JOIN_LOCKED_REASON = "本机已开启文件同步，不能加入别的设备；可在「服务器」的同步密钥里更换为同一把（需重置远端），或先关闭本机的文件同步"
    /** C 态加入行的一句话原因；完整说明见 [pairInfo] */
    const val JOIN_LOCKED_SHORT = "密钥属于同步库，在「服务器」里更换"

    /** 首次打开的说明（设计稿 §8，加上手机上的取用方式） */
    const val INTRO = "复制的文字会端到端加密后，只发给同一局域网内、持有同一把同步密钥的设备，不经过服务器。\n" +
        "被密码管理器标记的内容不会发送。\n" +
        "手机只在键盘弹出期间收发：键盘收起时复制的文字先留至多 10 分钟，下次弹出键盘时发出。" +
        "收到的内容默认不写进剪贴板，在键盘的剪贴板面板里取用；打开「自动写入剪贴板」后可直接粘贴。"

    /** B 态加入前的确认（A 态不问：本机密钥没给过别人，换掉不影响任何设备） */
    const val REPLACE_WARN = "加入后本机会离开当前互通圈，与原来圈里的设备不再互通。"
    /** 发码框里的说明：加入方只拿到密钥 */
    const val HOST_NO_CREDENTIALS = "对方只会拿到同步密钥，不会拿到本机的存储设置与密码。"

    /** 同一个码最多输错几次（与发码端一致） */
    const val MAX_TRIES = 3
    const val EXHAUSTED_TEXT = "这个配对码已作废（输错次数过多）。请在原设备上重新打开「添加设备」，再输入新的码。"
    const val CLOSED_TEXT = "对方的配对窗口已关闭（超时、已作废或被取消）。请在原设备上重新打开「添加设备」。"
    const val FILES_ON_ADVICE = "这台设备的文件同步正在使用另一把同步密钥，不能被配对码换掉。要让两台设备互通，" +
        "可在「添加设备」的那台设备上导入本机的配置文本（它的存储设置也会一并换成本机的）；或先在本机关闭文件同步再加入（本机会离开原来的同步库）；也可在本机「服务器」的同步密钥里换成对方的密钥（需重置远端）。"

    /** C 态的说明行：同库设备不用配对（不替换按钮） */
    const val SHARED_KEY_NOTE = "已通过文件同步共用同一把密钥，同一局域网内的设备开启「设备互联」后会自动互通。"
    const val ALREADY_SHARED_TEXT = "已在同一个互通圈，无需配对"
    const val JOINED_TEXT = "已加入对方的互通圈，本机现在与它互联"

    /** 能否加入别的设备：只有 C 态不能（「添加设备」任何状态都可用，C 态发码时对方只拿到密钥） */
    fun canJoin(state: KeyState): Boolean = state != KeyState.LOCKED

    /** 配对行的说明：C 态换成「为什么不能加入、该怎么办」 */
    fun pairDesc(state: KeyState): String = if (canJoin(state)) PAIR_DESC else JOIN_LOCKED_SHORT

    /** 子页切换时配对要做的事：[openHost] 开发码窗口、[closeHost] 关它，[search] 查找附近设备是否该开着 */
    data class PairActs(val openHost: Boolean, val closeHost: Boolean, val search: Boolean)

    /**
     * 从子页 [old] 到 [new]（不在同步页为 null）：进「添加设备」开窗、离开即关；只在「设备配对」页查找附近设备，
     * 进「添加设备」时本机在发码，查找暂停，回来再恢复。
     */
    fun pairActs(old: SyncFlow?, new: SyncFlow?): PairActs = PairActs(
        openHost = new == SyncFlow.PAIR_HOST && old != SyncFlow.PAIR_HOST,
        closeHost = old == SyncFlow.PAIR_HOST && new != SyncFlow.PAIR_HOST,
        search = new == SyncFlow.PAIR,
    )

    /** 「附近的设备」一组显示什么 */
    enum class NearbyView { LOCKED, NO_LAN, EMPTY, LIST }

    fun nearbyView(state: KeyState, noLan: Boolean, found: Int): NearbyView = when {
        !canJoin(state) -> NearbyView.LOCKED
        noLan -> NearbyView.NO_LAN
        found == 0 -> NearbyView.EMPTY
        else -> NearbyView.LIST
    }

    /** 配对行 ⓘ：只有 C 态（为什么不能加入、同圈设备怎么互通）；其余为 null */
    fun pairInfo(state: KeyState): String? =
        if (state == KeyState.LOCKED) "$SHARED_KEY_NOTE$JOIN_LOCKED_REASON。" else null

    /**
     * 配对行下的附加说明（不替换按钮）：只有 C 态。电脑版在附近已有同圈设备时也说一句，
     * 手机设置页停留时键盘收起、看不到附近设备，故不出。
     */
    fun pairNote(state: KeyState): String = if (state == KeyState.LOCKED) SHARED_KEY_NOTE else ""

    /** 状态行旁的圈号；没有密钥时为空 */
    fun circleLabel(circle: String): String = if (circle.isEmpty()) "" else "互通圈 $circle"

    /** `pair_join` 的回执 → 提示：核心回 `already_shared` 时说无需配对 */
    fun joinedText(reply: String?): String {
        val shared = reply?.let { runCatching { JSONObject(it).optBoolean("already_shared") }.getOrNull() } == true
        return if (shared) ALREADY_SHARED_TEXT else JOINED_TEXT
    }

    const val HOST_HINT = "在另一台设备上选中本机，输入下面的数字。仅限一次，输错 3 次作废。"
    /** 发码窗口没开着时的底部按钮 */
    const val HOST_RETRY = "重新生成配对码"
    const val HOST_CLOSED = "配对窗口已关闭"

    /**
     * 收到剪贴板的提示（不带正文）；null = 不提示。完整：自动写入时说可直接粘贴，否则说去剪贴板面板取；
     * 简短只说来源。
     */
    fun receivedToast(from: String, notify: SyncModel.ClipNotify, autoWrite: Boolean): String? {
        val head = "收到来自 ${from.ifBlank { "其他设备" }} 的剪贴板"
        return when (notify) {
            SyncModel.ClipNotify.OFF -> null
            SyncModel.ClipNotify.BRIEF -> head
            SyncModel.ClipNotify.FULL -> if (autoWrite) "$head，已写入剪贴板，可直接粘贴" else "$head，可在剪贴板面板取用"
        }
    }

    /**
     * 键盘内提示行用的短文案（一行约 30 字）；关闭提示的不会走到这里。
     * @param suggested 下方正显示粘贴建议，不必再说去哪取
     * @param count 合并的条数
     */
    fun receivedLine(from: String, notify: SyncModel.ClipNotify, autoWrite: Boolean, suggested: Boolean, count: Int): String {
        val head = if (count > 1) "收到 $count 条剪贴板" else "收到剪贴板"
        val tail = when {
            notify != SyncModel.ClipNotify.FULL -> ""
            autoWrite -> " · 可直接粘贴"
            suggested && count == 1 -> ""
            else -> " · 在剪贴板面板"
        }
        return "$head · ${from.ifBlank { "其他设备" }}$tail"
    }

    /** 状态行（单行；跨网段等较长的说明在卡底另起一行） */
    fun statusLine(enabled: Boolean): String = if (enabled) "已启用 · 仅局域网" else "未启用"

    /** 图片上限对话框确定：取整夹到 1..手机封顶；不是数字或与已保存的相同为 null（不写） */
    fun imageMaxChange(saved: SyncModel.Clip, input: String): SyncModel.Clip? {
        val mb = input.trim().toIntOrNull()?.let(SyncModel::clampImageMb) ?: return null
        return if (mb == saved.imageMaxMb) null else saved.copy(imageMaxMb = mb)
    }

    /** 收到时提示的下拉：选了别的才写 */
    fun notifyChange(saved: SyncModel.Clip, notify: SyncModel.ClipNotify): SyncModel.Clip? =
        if (notify == saved.notify) null else saved.copy(notify = notify)

    // ── 开关 ──

    /** 子开关即点即存：忙或没变为 null（不写），否则返回要写的新设置 */
    fun textToggle(saved: SyncModel.Clip, busy: Boolean, on: Boolean): SyncModel.Clip? =
        if (busy || saved.text == on) null else saved.copy(text = on)

    fun filesToggle(saved: SyncModel.Clip, busy: Boolean, on: Boolean): SyncModel.Clip? =
        if (busy || saved.files == on) null else saved.copy(files = on)

    enum class SwitchAct { CONFIRM, SEND, NOTHING }

    /** 关→开先看说明（确认前什么都不发）；开→关直接写；同态不动 */
    fun switchRequest(saved: Form, on: Boolean): SwitchAct = when {
        on && !saved.clip.enabled -> SwitchAct.CONFIRM
        !on && saved.clip.enabled -> SwitchAct.SEND
        else -> SwitchAct.NOTHING
    }

    /** 只改 `clip`，其余设置原样（set_settings 是整份覆盖） */
    fun optionSteps(saved: Form, clip: SyncModel.Clip): List<Step> =
        listOf(Step.SetSettings(saved.copy(clip = clip).toSettingsJson()))

    /** 确认说明后打开：先写设置，没有同步密钥再在本机生成一把（无存储也行）；已有密钥不重复生成 */
    fun enableSteps(saved: Form, hasKey: Boolean): List<Step> {
        val steps = optionSteps(saved, saved.clip.copy(enabled = true))
        return if (hasKey) steps else steps + Step.Command("create_key_local")
    }

    // ── 配对窗口 ──

    enum class WinState { OPEN, PAIRED, EXHAUSTED, EXPIRED, CLOSED }

    data class Window(val state: WinState, val attemptsLeft: Int, val expiresIn: Long)

    /** 同圈在线设备；`text` / `files` 为对方收不收文字图片 / 文件互传，`compat` 为 false 需升级 */
    data class Peer(val dev: String, val text: Boolean = true, val files: Boolean = true, val compat: Boolean = true) {
        val state get() = PeerState.of(files, compat)
    }

    /** `clip_peers` 的回执：同圈在线设备、正开着配对窗口的设备、本机的配对窗口 */
    data class Peers(
        val peers: List<Peer> = emptyList(),
        val pairing: List<String> = emptyList(),
        val window: Window? = null,
    )

    fun parsePeers(json: String): Peers = try {
        val o = JSONObject(json)
        fun devs(k: String): List<String> = o.optJSONArray(k)?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("dev")?.takeIf(String::isNotEmpty) }
        } ?: emptyList()
        // 旧版同步进程不回 text / files / compat：缺省都当 true
        val peers = o.optJSONArray("peers")?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                val e = a.optJSONObject(i) ?: return@mapNotNull null
                val dev = e.optString("dev").takeIf(String::isNotEmpty) ?: return@mapNotNull null
                Peer(dev, e.optBoolean("text", true), e.optBoolean("files", true), e.optBoolean("compat", true))
            }
        } ?: emptyList()
        val w = o.optJSONObject("window")?.let {
            Window(
                state = when (it.optString("state")) {
                    "open" -> WinState.OPEN
                    "paired" -> WinState.PAIRED
                    "exhausted" -> WinState.EXHAUSTED
                    "expired" -> WinState.EXPIRED
                    // 不认识的状态按已关处理：框跟着关，比一直开着一个失效的码稳妥
                    else -> WinState.CLOSED
                },
                attemptsLeft = it.optInt("attempts_left"),
                expiresIn = it.optLong("expires_in"),
            )
        }
        Peers(peers, devs("pairing"), w)
    } catch (e: JSONException) {
        Peers()
    }

    fun countdown(secs: Long): String = "%d:%02d".format(secs / 60, secs % 60)

    /** 发码框里的剩余次数提示；没人输错过为空 */
    fun attemptsNote(left: Int): String = if (left < MAX_TRIES) "刚才有人输错了配对码，还剩 $left 次机会" else ""

    /** 配对窗口结束时的提示；null = 用户自己取消或不认识的状态，不提示 */
    fun endToast(s: WinState): String? = when (s) {
        WinState.PAIRED -> "已添加设备"
        WinState.EXHAUSTED -> "配对码输错次数过多，已作废"
        WinState.EXPIRED -> "配对码已过期"
        WinState.OPEN, WinState.CLOSED -> null
    }

    /** 配对码分组显示（`482 916`），便于口头念给对方 */
    fun spaced(code: String): String = if (code.length == 6) "${code.substring(0, 3)} ${code.substring(3)}" else code

    fun codeOk(code: String): Boolean = code.trim().let { c -> c.length == 6 && c.all { it in '0'..'9' } }

    // ── 加入 ──

    sealed interface JoinPlan {
        data class Reject(val why: String) : JoinPlan
        /** 本机在别的互通圈里（B）：先让用户确认会离开它 */
        object Confirm : JoinPlan
        object Send : JoinPlan
    }

    fun joinPlan(state: KeyState, peer: String?, code: String): JoinPlan = when {
        // 按钮在 C 态已灰掉；状态在框开着时变了也不发
        !canJoin(state) -> JoinPlan.Reject(JOIN_LOCKED_REASON)
        peer == null -> JoinPlan.Reject("请先在列表里选择要加入的设备")
        !codeOk(code) -> JoinPlan.Reject("请输入对方设备上显示的 6 位数字")
        // 只有 B 要确认：A 的密钥没给过别人，换掉不影响任何设备；对方若本就同圈，核心回「无需配对」
        state == KeyState.CIRCLE -> JoinPlan.Confirm
        else -> JoinPlan.Send
    }

    fun joinStep(peer: String, code: String): Step =
        Step.Command("pair_join", JSONObject().put("code", code.trim()).put("peer", peer).toString())

    enum class JoinFail { WRONG_CODE, CLOSED, NOT_FOUND, FILES_ON, OTHER }

    /** 核心的失败原因（apps/sync 的 runner/lan.rs、clip/pairing.rs）翻成可操作的话 */
    fun joinError(e: String): Pair<JoinFail, String> = when {
        // 次序有讲究：「配对码不对，或对方的配对窗口已关闭」里也含「窗口已关闭」
        "配对码不对" in e -> JoinFail.WRONG_CODE to "配对码不对，请核对对方设备上显示的 6 位数字后重输。"
        "窗口已关闭" in e || "连接配对设备失败" in e -> JoinFail.CLOSED to CLOSED_TEXT
        "没找到该设备" in e -> JoinFail.NOT_FOUND to "没找到该设备，请确认对方正开着「添加设备」窗口，且两台设备在同一局域网。"
        "另一把同步密钥" in e || "本机已开启文件同步" in e -> JoinFail.FILES_ON to FILES_ON_ADVICE
        else -> JoinFail.OTHER to "加入失败：$e"
    }

    /** 连续错码计数：`(设备号, 次数)` */
    data class Bad(val dev: String = "", val count: Int = 0)

    /**
     * 一次加入失败之后的提示与新的错码计数。加入端收不到「已作废」（宿主作废后撤下公告），
     * 只能靠对同一设备连续错码的次数推断。
     */
    fun afterJoinFailure(e: String, dev: String, bad: Bad): Pair<String, Bad> {
        val (kind, text) = joinError(e)
        if (kind != JoinFail.WRONG_CODE) return text to bad
        val n = (if (bad.dev == dev) bad.count else 0) + 1
        return if (n >= MAX_TRIES) {
            EXHAUSTED_TEXT to Bad()
        } else {
            "${text}还可再试 ${MAX_TRIES - n} 次，之后码会作废。" to Bad(dev, n)
        }
    }

    /** 列表更新后：错过码的设备没到 3 次就消失，只能说窗口已关（对方取消、超时或被别人配走都有可能） */
    fun vanished(bad: Bad, pairing: List<String>): Boolean = bad.count > 0 && bad.dev.isNotEmpty() && bad.dev !in pairing
}
