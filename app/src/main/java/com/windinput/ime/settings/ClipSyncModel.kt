package com.windinput.ime.settings

import com.windinput.ime.settings.SyncModel.Form
import com.windinput.ime.settings.SyncModel.Step
import org.json.JSONException
import org.json.JSONObject

/**
 * 同步页「同步剪贴板」卡的纯逻辑：与电脑版设置端同一套语义与文案（wind-setting `pages/sync/clip.rs`），
 * 差别只在手机只有键盘弹出期间收发（引擎由输入法服务按键盘显隐启停，见 SyncHub），
 * 所以设置页不列「附近设备」——停在设置页时键盘是收起的，列出来永远是空的。
 */
internal object ClipSyncModel {
    /** 只有移动数据时打开配对框的提示 */
    const val NO_LAN_PAIR = "当前没有连接 Wi-Fi、以太网，也没有开热点，无法在局域网里配对"


    const val TITLE = "同步剪贴板"
    const val DESC = "在同一局域网的设备之间同步复制的文字"
    const val AUTO_WRITE = "自动写入剪贴板"
    const val AUTO_WRITE_DESC = "收到后直接写入本机剪贴板；关闭时在键盘的剪贴板面板里取用，不改动剪贴板"
    const val IMAGES = "同步图片"
    const val IMAGES_DESC = "仅同一局域网内；单张上限在「高级选项」里设"
    const val NOTIFY = "接收提示"
    const val NOTIFY_DESC = "收到时弹出提示：完整（说明怎么取用）、简短（只说来源）或不提示"
    const val ADVANCED = "高级选项"
    const val ADVANCED_DESC = "单张图片上限等"
    const val IMAGE_MAX = "单张图片上限"
    const val IMAGE_MAX_HINT = "仅同一局域网内同步；大图传输较慢；手机端最多 50 MB"
    const val PAIR = "设备配对"
    const val PAIR_DESC = "给新设备配对，或让本机加入另一台设备的同步圈"
    const val SUBNET_HINT = "只在同一局域网内、键盘弹出期间收发（键盘收起时复制的先留 10 分钟，下次弹出时发出）；不同网段的设备本版本不会互相同步"

    /** 首次打开的说明（设计稿 §8，加上手机上的取用方式） */
    const val INTRO = "复制的文字会端到端加密后，只发给同一局域网内、持有同一把同步密钥的设备，不经过服务器。\n" +
        "被密码管理器标记的内容不会发送。\n" +
        "手机只在键盘弹出期间收发：键盘收起时复制的文字先在内存里留至多 10 分钟，下次弹出键盘时发出。" +
        "收到的内容默认不会写进剪贴板，会出现在键盘的剪贴板面板里（标出来源设备）；" +
        "打开「自动写入剪贴板」后可直接粘贴。收到时的提示可在「接收提示」里改为简短或关闭。"

    const val REPLACE_WARN = "此设备已有同步密钥。加入后将改用对方的密钥；若这台设备此前和别的设备配对或同步过，那些设备将不再与它互通。确定要加入吗？"

    /** 同一个码最多输错几次（与发码端一致） */
    const val MAX_TRIES = 3
    const val EXHAUSTED_TEXT = "这个配对码已作废（输错次数过多）。请在原设备上重新打开「添加设备」，再输入新的码。"
    const val CLOSED_TEXT = "对方的配对窗口已关闭（超时、已作废或被取消）。请在原设备上重新打开「添加设备」。"
    const val FILES_ON_ADVICE = "这台设备的文件同步正在使用另一把同步密钥，不能被配对码换掉。要让两台设备互通，" +
        "可在「添加设备」的那台设备上导入本机的配置文本（它的存储设置也会一并换成本机的），或在本机重置同步后再加入。"

    /** 已通过文件同步共用同一把密钥：不必配对 */
    const val SHARED_KEY_NOTE = "已通过文件同步共用同一把密钥，同一局域网内的设备开启「同步剪贴板」后会自动互通，无需配对。"
    const val ALREADY_SHARED_TEXT = "两台设备已经使用同一把同步密钥，无需配对"
    const val JOINED_TEXT = "已加入对方的同步圈，本机现在与它同步剪贴板"

    /** 本机已有密钥且文件同步已加入：同一把密钥的设备自动互通，卡里不给配对按钮，改为说明 */
    fun keySharedByFiles(saved: Form, hasKey: Boolean, joined: Boolean): Boolean =
        hasKey && joined && saved.enabled && !saved.backendBlank

    /** `pair_join` 的回执 → 提示：核心回 `already_shared` 时说无需配对 */
    fun joinedText(reply: String?): String {
        val shared = reply?.let { runCatching { JSONObject(it).optBoolean("already_shared") }.getOrNull() } == true
        return if (shared) ALREADY_SHARED_TEXT else JOINED_TEXT
    }

    const val HOST_HINT = "在另一台设备上打开「加入设备」，选择本机并输入下面的 6 位数字。码只能用一次，输错 3 次即作废。"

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

    /** 状态行（单行；跨网段等较长的说明在卡底另起一行） */
    fun statusLine(enabled: Boolean): String = if (enabled) "已启用 · 仅局域网" else "未启用"

    /** 高级选项框保存：输入取整夹到 1..200 后与已保存的比；没变或不是数字为 null（只关框） */
    fun advancedClip(saved: SyncModel.Clip, input: String): SyncModel.Clip? {
        val mb = input.trim().toIntOrNull()?.let(SyncModel::clampImageMb) ?: return null
        return if (mb == saved.imageMaxMb) null else saved.copy(imageMaxMb = mb)
    }

    // ── 开关 ──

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

    /** `clip_peers` 的回执：同圈在线设备、正开着配对窗口的设备、本机的配对窗口 */
    data class Peers(
        val peers: List<String> = emptyList(),
        val pairing: List<String> = emptyList(),
        val window: Window? = null,
    )

    fun parsePeers(json: String): Peers = try {
        val o = JSONObject(json)
        fun devs(k: String): List<String> = o.optJSONArray(k)?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("dev")?.takeIf(String::isNotEmpty) }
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
        Peers(devs("peers"), devs("pairing"), w)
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
        /** 本机已有同步密钥：先让用户确认会被换掉 */
        object Confirm : JoinPlan
        object Send : JoinPlan
    }

    fun joinPlan(saved: Form, hasKey: Boolean, peer: String?, code: String): JoinPlan = when {
        peer == null -> JoinPlan.Reject("请先在列表里选择要加入的设备")
        !codeOk(code) -> JoinPlan.Reject("请输入对方设备上显示的 6 位数字")
        // 文件同步开着时密钥不会被换掉（核心判：同一把回「无需配对」，不同的拒绝），不必先确认
        saved.enabled && !saved.backendBlank -> JoinPlan.Send
        hasKey -> JoinPlan.Confirm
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
