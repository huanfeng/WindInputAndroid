package com.windinput.ime.settings

import java.net.URI
import java.net.URISyntaxException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * 「同步与互联」页的纯逻辑（可测）：状态快照、存储表单、命令步骤序列、设备与分组、身份选项、文案。
 * 界面（SyncSection）只管画与调用。照桌面设置端 `wind-setting/src/pages/sync/model.rs`、`wizard.rs` 翻译，
 * JSON 形状同桌面 `sync.getSettings` / `sync.status` / `sync.command`。
 *
 * 与桌面的差别只有两处：设备类别固定为手机（核心只把 `android` 平台算作手机），
 * 「立即同步」走 `command("sync_now")` 而不是 core 的 `sync.now`。
 */
internal object SyncModel {

    // ───────────────────────────── 状态 ─────────────────────────────

    /** 阶段的中文说明；不认识的原样带出 */
    fun phaseText(phase: String): String = when (phase) {
        "not_installed" -> "未安装同步组件"
        "disabled" -> "未启用"
        "not_configured" -> "未配置存储后端"
        "starting" -> "启动中…"
        "needs_setup" -> "需要生成或粘贴同步密钥"
        "idle" -> "空闲，已是最新"
        "syncing" -> "同步中…"
        "resetting" -> "正在清空远端…"
        "creating" -> "正在创建同步库…"
        "checking" -> "正在连接并核对…"
        "error" -> "出错"
        "halted" -> "已停止，需要处理"
        "" -> "状态未知"
        else -> "状态：$phase"
    }

    /** 大批量删除护栏的标记（runner.rs 的 MASS_MARK） */
    private const val MASS_MARK = "为防误删已暂停"

    /** 文件正在被编辑、本轮暂缓的标记 */
    private const val EDITING_MARK = "正在被编辑，本轮暂不同步"

    /** 撞号错误里的标记（wind-sync 的 error.rs） */
    private const val DUPLICATE_MARK = "相同设备号"

    /** 同步线程正忙时对命令的回绝（runner.rs 的 BUSY_MSG） */
    private const val BUSY_MSG = "正在同步，请稍后再试"

    enum class ErrorKind { NONE, DANGER, NOTICE, MASS_DELETE, UPDATE }

    fun classifyError(phase: String, err: String, updateNotice: String = ""): ErrorKind = when {
        updateNotice.isNotEmpty() -> ErrorKind.UPDATE
        err.isEmpty() -> ErrorKind.NONE
        phase == "halted" && MASS_MARK in err -> ErrorKind.MASS_DELETE
        phase == "error" && EDITING_MARK in err -> ErrorKind.NOTICE
        else -> ErrorKind.DANGER
    }

    /** 命令失败的文案与是否只是提示（「正在同步，请稍后再试」不算故障） */
    fun failureText(label: String, e: String): Pair<String, Boolean> =
        when {
            BUSY_MSG in e || e.trim() == LINK_IMPORT_BUSY || e.trim() == CLEAR_BUSY -> e.trim() to true
            e.trim() == BACKEND_UNKNOWN -> e.trim() to false
            else -> "${label}失败：$e" to false
        }

    /** 导入配置文本进行中，核心拒绝改配置的回绝（wind_sync_ipc::LINK_IMPORT_BUSY，整串比对；对照测试见 sync_link_consts.rs） */
    const val LINK_IMPORT_BUSY = "正在导入配置文本，请稍后"

    /** 清除同步配置进行中，核心拒绝其他命令的回绝（wind_sync_ipc::CLEAR_BUSY，整串比对） */
    const val CLEAR_BUSY = "正在清除同步配置，请稍后"

    /** 本机所处的互通圈状态（核心 `key_state`，设计 `WindInput/docs/design/sync-clipboard.md` §3.1） */
    enum class KeyState {
        /** 还没有同步密钥 */
        NONE,
        /** A：本机生成、从没给过别的设备 */
        FREE,
        /** B：密钥已与别的设备共用，文件同步没开 */
        CIRCLE,
        /** C：文件同步开着，密钥属于同步库，不能被配对换掉 */
        LOCKED;

        companion object {
            /**
             * `raw` 为空而 `hasKey` 为真：原生库是加入 key_state 之前的旧版（部署前须先跑 `scripts/build-rust.sh`），
             * 按「在圈里」处理——加入前宁可多确认一次，也不悄悄换掉可能已共用的密钥。
             */
            fun of(raw: String, hasKey: Boolean): KeyState = when (raw) {
                "free" -> FREE
                "circle" -> CIRCLE
                "locked" -> LOCKED
                "" -> if (hasKey) CIRCLE else NONE
                else -> NONE
            }
        }
    }

    data class Status(
        val installed: Boolean = true,
        val enabled: Boolean = false,
        val phase: String = "",
        val lastOk: Long? = null,
        val lastError: String = "",
        /** 非空 = 需要更新清风输入法才能继续（远端同步库格式级别高于本机），内容即提示原文 */
        val updateNotice: String = "",
        val pending: Int = 0,
        val conflicts: Int = 0,
        val hasSecret: Boolean = false,
        /** 本机已加入同步库（持有同步密钥） */
        val joined: Boolean = false,
        /** 本机持有同步密钥（含只开剪贴板时本地生成、配对得来的）；joined 还要求在存储上核对过 */
        val hasKey: Boolean = false,
        /** 互通圈状态：决定「加入设备」可不可用、要不要先确认 */
        val keyState: KeyState = KeyState.NONE,
        /** 互通圈号（6 位 hex，由密钥单向派生）；没有密钥为空 */
        val circle: String = "",
        val device: String = "",
        /** 本机在名册里的显示名（设置里的名称，没填时为核心取的默认名）；从没跑过同步时为空 */
        val deviceName: String = "",
        val group: String = "",
        val groupName: String = "",
        /** 加入远端后还没确认本机身份：确认前核心不同步 */
        val needsIdentity: Boolean = false,
        /** 名册里有与本机同号的设备时身份页的默认项：`restore` 或 `new_device`（同型号手机撞号） */
        val sameIdDefault: String = SAME_ID_NEW_DEVICE,
        /** 已移除（不在名册里）但远端仍有学习数据的设备号 */
        val removedWithData: List<String> = emptyList(),
        /** 远端空间占用的缓存；从未统计过为 null */
        val usage: Usage? = null,
        val usageBusy: Boolean = false,
        /** 上次统计失败的原因 */
        val usageError: String? = null,
        /** 官方同步的账号状态；存储不是官方同步或还没取到时为 null */
        val official: Official? = null,
        /** 进行中或刚结束的登录 */
        val login: Login? = null,
    ) {
        val errorKind: ErrorKind get() = classifyError(phase, lastError, updateNotice)

        /** 已加入同步库：显示全部区块，否则只有介绍与「开始配置…」。总开关关了仍算已配置 */
        val configured: Boolean get() = installed && joined

        /** 撞号：另一台设备在用本机的设备号 */
        val duplicateDevice: Boolean get() = DUPLICATE_MARK in lastError
    }

    fun parseStatus(json: String): Status = try {
        val o = JSONObject(json)
        Status(
            installed = o.optBoolean("installed", true),
            enabled = o.optBoolean("enabled"),
            phase = o.optString("phase"),
            lastOk = if (o.isNull("last_ok")) null else o.optLong("last_ok"),
            lastError = if (o.isNull("last_error")) "" else o.optString("last_error"),
            updateNotice = if (o.isNull("update_notice")) "" else o.optString("update_notice"),
            pending = o.optInt("pending"),
            conflicts = o.optInt("conflicts"),
            hasSecret = o.optBoolean("has_secret"),
            joined = o.optBoolean("joined"),
            hasKey = o.optBoolean("has_key"),
            keyState = KeyState.of(o.optString("key_state"), o.optBoolean("has_key")),
            circle = o.optString("circle"),
            device = o.optString("device"),
            deviceName = o.optString("device_name"),
            group = o.optString("group"),
            groupName = o.optString("group_name"),
            needsIdentity = o.optBoolean("needs_identity"),
            sameIdDefault = o.optString("same_id_default").ifEmpty { SAME_ID_NEW_DEVICE },
            removedWithData = o.optJSONArray("removed_with_data")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }
            } ?: emptyList(),
            usage = o.optJSONObject("usage")?.let(::parseUsage),
            official = o.optJSONObject("official")?.let(::parseOfficial),
            login = o.optJSONObject("login")?.let(::parseLogin),
            usageBusy = o.optBoolean("usage_busy"),
            usageError = if (o.isNull("usage_error")) null else o.optString("usage_error").ifEmpty { null },
        )
    } catch (e: JSONException) {
        Status()
    }

    // ───────────────────────────── 空间占用 ─────────────────────────────

    /** 远端空间占用（核心 `status.usage`），单位字节 */
    data class Usage(
        val computedAt: Long = 0,
        val total: Long = 0,
        /** 文件数据：各设备共用、按内容去重 */
        val blobs: Long = 0,
        /** 其中等待回收的旧版本；有设备清单解不开时无法确定（null） */
        val blobsUnreferenced: Long? = null,
        val devices: List<DeviceUsage> = emptyList(),
        /** 设备清单等小项 */
        val other: Long = 0,
        /** 文件数据里仅由某资源类别引用的部分；远端清单解不开时为 null */
        val resources: ResourceUsage? = null,
        val provider: ProviderUsage? = null,
    ) {
        /** 存储服务的剩余空间；没有总容量也没有剩余为 null */
        val providerFree: Long?
            get() = provider?.let { p -> p.available ?: p.quota?.let { maxOf(it - p.used, 0L) } }
    }

    /** 存储服务口径：WebDAV 只有此目录已用与剩余，总容量只有官方服务给 */
    data class ProviderUsage(val used: Long = 0, val available: Long? = null, val quota: Long? = null)

    data class DeviceUsage(val id: String, val learned: Long = 0, val stats: Long = 0)

    /** 远端各资源类别（方案、主题、扩展）占的字节数 */
    data class ResourceUsage(val schemas: Long = 0, val themes: Long = 0, val extensions: Long = 0)

    private fun JSONObject.optLongOrNull(key: String): Long? = if (has(key) && !isNull(key)) optLong(key) else null

    private fun parseUsage(o: JSONObject): Usage {
        val devs = o.optJSONArray("devices")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
                DeviceUsage(it.optString("id"), it.optLong("learned"), it.optLong("stats"))
            }.filter { it.id.isNotEmpty() }
        } ?: emptyList()
        return Usage(
            computedAt = o.optLong("computed_at"),
            total = o.optLong("total"),
            blobs = o.optLong("blobs"),
            blobsUnreferenced = o.optLongOrNull("blobs_unreferenced"),
            devices = devs,
            other = o.optLong("other"),
            resources = o.optJSONObject("resources")?.let {
                ResourceUsage(it.optLong("schemas"), it.optLong("themes"), it.optLong("extensions"))
            },
            provider = o.optJSONObject("provider")?.let {
                ProviderUsage(it.optLong("used"), it.optLongOrNull("available"), it.optLongOrNull("quota"))
            },
        )
    }

    /** 官方同步的账号状态，时间为 Unix 秒；[state] 为 `active` / `read_only` / `purged` / `none` */
    data class Official(
        val account: String = "",
        val used: Long = 0,
        val quota: Long = 0,
        val state: String = "",
        val expiresAt: Long? = null,
        val purgeAt: Long? = null,
        val manageUrl: String = "",
    )

    /** 登录进度；[id] 与 `login_start` 回执的 `id` 相同，[state] 为 `waiting` / `ok` / `error`，[method] 为 `browser` / `device` / `app`，[expiresAt] 为截止时间（Unix 秒，0 = 未知） */
    data class Login(
        val id: Long = 0,
        val state: String = "",
        val method: String = "",
        val url: String = "",
        val userCode: String = "",
        val verificationUri: String = "",
        val expiresAt: Long = 0,
        val accountId: String = "",
        val account: String = "",
        val error: String = "",
    )

    private fun parseOfficial(o: JSONObject) = Official(
        account = o.optString("account"),
        used = o.optLong("used"),
        quota = o.optLong("quota"),
        state = o.optString("state"),
        expiresAt = o.optLongOrNull("expires_at"),
        purgeAt = o.optLongOrNull("purge_at"),
        manageUrl = o.optString("manage_url"),
    )

    private fun parseLogin(o: JSONObject) = Login(
        id = o.optLong("id"),
        state = o.optString("state"),
        method = o.optString("method"),
        url = o.optString("url"),
        userCode = o.optString("user_code"),
        verificationUri = o.optString("verification_uri"),
        expiresAt = o.optLong("expires_at"),
        accountId = o.optString("account_id"),
        account = o.optString("account"),
        error = o.optString("error"),
    )

    /** 官方同步还没取到账号状态时「已用空间」的值 */
    const val OFFICIAL_USAGE_NONE = "暂无"

    /** 官方同步「已用空间」行的值：`已用 / 总量` */
    fun officialUsageLine(o: Official): String = "${usageSize(o.used)} / ${usageSize(o.quota)}"

    /** 官方同步的明细各行：与「已用空间」同一份账号用量；服务端不给分项，不列文件数据等分类 */
    fun officialUsageRows(o: Official): List<Pair<String, String>> = listOf(
        "已用" to usageSize(o.used),
        "剩余" to usageSize((o.quota - o.used).coerceAtLeast(0)),
        "总容量" to usageSize(o.quota),
    )

    /** 官方同步「已用空间」行的说明：按账号状态给出到期、已满或只读提示；日期按 [zone] */
    @Suppress("UNUSED_PARAMETER")
    fun officialUsageDesc(o: Official, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        fun date(ts: Long?): String? = ts?.let { fmt.format(Instant.ofEpochSecond(it).atZone(zone)) }
        return when (o.state) {
            "none" -> "尚未开通官方同步，请到账号中心查看"
            "read_only" -> date(o.purgeAt)?.let { "官方同步已到期，云端数据只读，$it 删除" } ?: "官方同步已到期，云端数据只读"
            "active" ->
                if (o.quota > 0 && o.used >= o.quota) "云端空间已满，新改动暂不上传"
                else date(o.expiresAt)?.let { "到期日 $it" } ?: ""
            else -> ""
        }
    }

    /** 「已用空间」的说明要用警示色：云端只读，或空间已满 */
    fun officialUsageWarns(o: Official): Boolean = o.state == "read_only" || (o.state == "active" && o.quota > 0 && o.used >= o.quota)

    /** 云端能写（重置远端等）：只读、已删除、未开通时不能 */
    fun officialWritable(o: Official): Boolean = o.state != "read_only" && o.state != "purged" && o.state != "none"

    /** 向导第 1 步选官方同步时的说明（没有地址与密码要填） */

    /** 登录失效（wind_sync_ipc::RELOGIN，整串比对） */
    const val RELOGIN = "登录已失效，请重新登录"

    /** 导入官方账号的配置文本、本机却没登录（wind_sync_ipc::LINK_NEED_LOGIN） */
    const val LINK_NEED_LOGIN = "请先登录配置文本里的清风账号"

    /** 登录到的账号与配置文本、已保存的账号不是同一个（wind_sync_ipc::LINK_ERR_OTHER_ACCOUNT） */
    const val LINK_ERR_OTHER_ACCOUNT = "配置文本属于另一个账号"

    /** 官方同步需要（重新）登录：从没登录过（没有令牌），或同步进程报令牌失效 */
    fun needsLogin(saved: Form, s: Status): Boolean =
        saved.kind == BackendKind.OFFICIAL && (!s.hasSecret || s.lastError == RELOGIN)

    /** 存储卡：登录失效时的一行（整行进登录） */
    const val ROW_RELOGIN = "重新登录"
    const val RELOGIN_DESC = "登录已失效或尚未登录，登录后继续同步"

    /** 存储卡里进向导、开账号中心的两行 */
    const val ROW_RECONFIGURE = "重新配置"
    const val RECONFIGURE_DESC = "更换同步存储或账号"
    const val ROW_ACCOUNT_CENTER = "账号中心"
    const val ACCOUNT_CENTER_DESC = "管理清风账号与套餐"

    /** 账号中心的网址：只有官方同步、且是 https 才给（行才出现），否则 null */
    fun accountCenterUrl(saved: Form, s: Status): String? =
        s.official?.manageUrl?.takeIf { saved.kind == BackendKind.OFFICIAL && isHttpsUrl(it) }

    /** 「已用空间」整行可点进明细：统计过才有明细 */
    fun usageHasDetail(s: Status): Boolean = s.usage != null

    /** 云端只读时「重置远端」不可用的说明 */
    const val RESET_READ_ONLY = "云端数据只读，暂不能重置远端"

    /** 登录步：等授权时的提示 */
    const val LOGIN_BROWSER_HINT = "已在浏览器打开授权页，完成后回到这里"

    /** 登录步：验证码方式的提示 */
    const val LOGIN_DEVICE_HINT = "在任意设备的浏览器打开下面的网址，输入这个验证码："

    /** 重新配置时登录到了另一个账号：同步只认已保存的账号 */
    const val SWITCH_ACCOUNT_HINT = "要换用其他账号，请先在同步页清除同步配置"

    /** 已存官方账号时导入另一个官方账号的配置文本：同步只认已保存的账号，登录前就拦下 */
    fun linkSwitchesAccount(saved: Form, p: LinkInspect.Ok): Boolean =
        saved.kind == BackendKind.OFFICIAL && p.kind == BackendKind.OFFICIAL &&
            saved.officialAccountId.isNotBlank() && saved.officialAccountId.trim() != p.accountId.trim()

    /** 同上时导入页的错误 */
    const val LINK_SWITCH_ACCOUNT = "$LINK_ERR_OTHER_ACCOUNT。$SWITCH_ACCOUNT_HINT"

    /** 登录状态的截止时间已过却仍在等 */
    const val LOGIN_TIMED_OUT = "登录已超时，请重试"

    /** 授权页打不开时的提示，带原因 */
    fun browserOpenFailed(reason: String): String = "无法打开浏览器（$reason），可改用验证码登录"

    /** 登录失败时错误下方的补充说明：重新配置官方同步而登录到另一个账号时给 [SWITCH_ACCOUNT_HINT]；导入配置文本（[linkMode]）不加 */
    fun loginErrorHint(saved: Form, err: String, linkMode: Boolean): String =
        if (!linkMode && saved.kind == BackendKind.OFFICIAL && err.trim() == LINK_ERR_OTHER_ACCOUNT) SWITCH_ACCOUNT_HINT else ""

    /** 授权回跳地址（wind_sync_ipc::APP_REDIRECT） */
    const val APP_REDIRECT = "com.windinput.ime:/oauth/callback"

    /** 是授权回跳：scheme 与路径都对上、没有主机。Manifest 只按 scheme 过滤，任何 `com.windinput.ime:` 链接都会进来 */
    fun isOAuthCallback(uri: String): Boolean {
        val u = try {
            URI(uri)
        } catch (e: URISyntaxException) {
            return false
        }
        return u.scheme == "com.windinput.ime" && u.rawAuthority == null && u.rawPath == "/oauth/callback"
    }

    /** 外部打开的网址（账号中心、验证码页）只放行 https */
    fun isHttpsUrl(url: String): Boolean {
        val u = try {
            URI(url.trim())
        } catch (e: URISyntaxException) {
            return false
        }
        return u.scheme.equals("https", ignoreCase = true) && !u.host.isNullOrEmpty()
    }

    /** 向导里官方同步登录的进度 */
    enum class LoginPhase {
        IDLE,
        /** `login_start` 已发、回执未到：这时的状态可能还是上一次登录的，不看 */
        STARTING,
        /** 等用户授权；状态里的 `login` 变成 ok / error 再往下走 */
        WAITING,
        /** 登录成功，正在存设置并测试连接（或导入配置文本） */
        BINDING,
        FAILED,
    }

    /** 状态里的登录进度对本次登录意味着什么 */
    sealed interface LoginEvent {
        data object None : LoginEvent
        data class Ok(val accountId: String, val account: String) : LoginEvent
        data class Failed(val error: String) : LoginEvent
        /** 截止时间已过仍在等：按超时失败，并取消核心里的这次登录 */
        data object Expired : LoginEvent
    }

    /**
     * 只看本向导发起（编号 [loginId] 与方式都相同）、回执已到（[LoginPhase.WAITING]）的这次登录；
     * 成功时有命令在途先不动，结束后的刷新会再带来。[now] 为当前 Unix 秒
     */
    fun loginEvent(phase: LoginPhase, method: String, l: Login?, busy: Boolean, loginId: Long = 0, now: Long = 0): LoginEvent = when {
        l == null || phase != LoginPhase.WAITING || l.method != method || l.id != loginId -> LoginEvent.None
        l.state == "waiting" && l.expiresAt > 0 && now >= l.expiresAt -> LoginEvent.Expired
        l.state == "ok" && !busy -> LoginEvent.Ok(l.accountId, l.account)
        l.state == "error" -> LoginEvent.Failed(l.error)
        else -> LoginEvent.None
    }

    /** 等待回收量无法确定时的显示 */
    const val UNREFERENCED_UNKNOWN = "暂时无法统计"

    /** 明细页底部的说明 */
    const val USAGE_NOTE = "按加密后的大小统计。旧版本保留 7 天后自动清理。"
    const val USAGE_INTRO = "按加密后的大小统计"

    /** 空间大小：1024 进制，B 取整，KB 起一位小数 */
    fun usageSize(n: Long): String {
        if (n < 1024) return "$n B"
        val units = arrayOf("KB", "MB", "GB")
        var v = n / 1024.0
        var i = 0
        while (v >= 1024.0 && i + 1 < units.size) {
            v /= 1024.0
            i++
        }
        return String.format(java.util.Locale.ROOT, "%.1f %s", v, units[i])
    }

    /** 存储卡「已用空间」行的值 */
    fun usageLine(s: Status): String {
        if (s.usageBusy) return "统计中…"
        val u = s.usage ?: return "未统计"
        val free = u.providerFree
        return "已用 ${usageSize(u.total)}" + (if (free != null) " · 网盘剩余 ${usageSize(free)}" else "")
    }

    /** 「已用空间」行的说明：统计时间与上次失败原因 */
    fun usageDesc(s: Status, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        val parts = mutableListOf<String>()
        s.usage?.let { parts += "统计于" + lastSeenText(it.computedAt, today, zone) }
        s.usageError?.let { parts += "上次统计失败：$it" }
        return parts.joinToString("；")
    }

    /** 「刷新」可点：没有命令在途、不在统计、也不在同步 */
    fun canRefreshUsage(s: Status, busy: Boolean): Boolean = !busy && !s.usageBusy && s.phase != "syncing"

    /** 明细里的设备名：名册显示名；名册没取到显示设备号；取到但没有它的标为已移除 */
    fun deviceUsageLabel(id: String, roster: List<Device>): String {
        if (roster.isEmpty()) return id
        val d = roster.firstOrNull { it.id == id } ?: return "已移除的设备（$id）"
        return if (d.readable && d.name.isNotBlank()) d.name else id
    }

    /** 明细的值够短就放在行右侧，长的（各设备的两项）放副标题，免得把标题挤成多行 */
    fun usageValueInline(value: String): Boolean = value.length <= 12

    /** 明细页的各行 (名称, 值) */
    fun usageRows(u: Usage, roster: List<Device>): List<Pair<String, String>> {
        val rows = mutableListOf(
            "合计" to usageSize(u.total),
            "文件数据" to usageSize(u.blobs),
            "其中等待回收的旧版本" to (u.blobsUnreferenced?.let(::usageSize) ?: UNREFERENCED_UNKNOWN),
        )
        u.resources?.let { r ->
            rows += "其中方案" to usageSize(r.schemas)
            rows += "其中主题" to usageSize(r.themes)
            rows += "其中扩展" to usageSize(r.extensions)
        }
        for (d in u.devices) {
            rows += deviceUsageLabel(d.id, roster) to "学习数据 ${usageSize(d.learned)} · 打字统计 ${usageSize(d.stats)}"
        }
        rows += "其他" to usageSize(u.other)
        u.provider?.let { p ->
            rows += "此目录已用" to usageSize(p.used)
            u.providerFree?.let { rows += "网盘剩余" to usageSize(it) }
            p.quota?.let { rows += "总容量" to usageSize(it) }
        }
        return rows
    }

    // ───────────────────────────── 已移除设备的数据 ─────────────────────────────

    /** 设备列表页末行的值；没有已移除设备的数据返回空串（行隐藏） */
    fun purgeSummary(devs: List<String>): String = if (devs.isEmpty()) "" else "已移除设备的数据：${devs.size} 台"

    /**
     * 「设备」卡里进设备列表那一行的摘要：共几台（多于一组时带组数），有已移除设备的数据待清理时补一句；
     * 名册没到时说读取中或读取失败。
     */
    fun devicesSummary(devs: List<Device>, err: String, removedWithData: Int): String {
        if (devs.isEmpty()) return if (err.isNotEmpty()) "读取失败" else "读取中…"
        val groups = devs.map { it.group }.distinct().size
        val head = if (groups > 1) "共 ${devs.size} 台 · $groups 组" else "共 ${devs.size} 台"
        return if (removedWithData > 0) "$head · 有数据待清理" else head
    }

    const val PURGE_WARN = "清除后其他设备的次数会减去它们的部分，无法恢复"
    const val PURGE_INTRO = "这些设备已移除，数据仍留在存储里"
    const val PURGE_LINE = "清除后无法恢复"

    fun purgeConfirmText(n: Int): String = "将清除 $n 台设备留在存储里的数据，无法恢复。"

    /** 逐个清除：每台设备一条 `purge_device` */
    fun purgeSteps(devs: List<String>): List<Step> =
        devs.map { Step.Command("purge_device", JSONObject().put("device", it).toString()) }

    /** 逐个清除中途失败：已清几台、哪台失败（同桌面 step_failure_for） */
    fun purgeFailure(index: Int, devs: List<String>, e: String): String =
        "已清除 $index 台，${devs.getOrNull(index) ?: "?"} 失败：$e"

    // ───────────────────────────── 同步内容 ─────────────────────────────

    /** 各类内容是否参与同步（本机设置，不随同步传播），缺省全开 */
    data class Content(
        val learned: Boolean = true,
        val completion: Boolean = true,
        val stats: Boolean = true,
        /** 体量较大的资源类：关闭即整类退出同步（本机文件保留） */
        val schemas: Boolean = true,
        val themes: Boolean = true,
        val extensions: Boolean = true,
    )

    const val SCHEMAS_DESC = "输入方案"
    const val THEMES_DESC = "皮肤"
    const val RESOURCE_OFF_HINT = "已关闭的类别不再同步；云端空间要等其他设备也关闭后才释放"

    /** 本机体量达到它就在说明里标「较大」 */
    const val LARGE_LOCAL_BYTES = 50L shl 20

    /** 本机用户目录里各类资源的体量（字节），只读元数据；皮肤在 `themes/` 与 `mobile/skins/` */
    data class LocalSizes(val schemas: Long = 0, val themes: Long = 0, val extensions: Long = 0)

    private fun dirSize(dir: java.io.File): Long =
        dir.listFiles()?.sumOf { if (it.isDirectory) dirSize(it) else it.length() } ?: 0L

    fun localSizes(userRoot: java.io.File): LocalSizes = LocalSizes(
        schemas = dirSize(java.io.File(userRoot, "schemas")),
        themes = dirSize(java.io.File(userRoot, "themes")) + dirSize(java.io.File(userRoot, "mobile/skins")),
        extensions = dirSize(java.io.File(userRoot, "extensions")),
    )

    /** 资源类开关的说明：基础说明加本机现有体量，较大时标出 */
    fun resourceDesc(base: String, bytes: Long): String =
        "$base · 本机 ${usageSize(bytes)}" + if (bytes >= LARGE_LOCAL_BYTES) "，较大" else ""

    /** 向导内容步顶上一行：云端已有什么。统计中或还没统计过时提示等待 */
    fun cloudContentLine(u: Usage?, busy: Boolean): String = when {
        u == null || busy -> "正在统计云端内容…"
        u.total == 0L -> "云端还没有数据。"
        u.resources != null ->
            "云端已有：方案 ${usageSize(u.resources.schemas)} · 主题 ${usageSize(u.resources.themes)} · " +
                "扩展 ${usageSize(u.resources.extensions)}（共 ${usageSize(u.total)}）"
        else -> "云端已占用 ${usageSize(u.total)}。"
    }

    /** 收到剪贴板时的提示：完整（说明怎么取）/ 简短（只说来源）/ 不提示；线上为 `full` / `brief` / `off` */
    enum class ClipNotify(val wire: String, val label: String) {
        FULL("full", "完整"),
        BRIEF("brief", "简短"),
        OFF("off", "关闭"),
        ;

        companion object {
            /** 不认识的值按完整（同核心） */
            fun of(s: String?): ClipNotify = entries.firstOrNull { it.wire == s } ?: FULL
        }
    }

    /**
     * 单张图片上限（MB）：出厂值同核心 `wind_sync_ipc`；手机上封顶 50（桌面可到 200）——整张图在 Rust、
     * UniFFI 回调与 Java 堆里各有一份，再大容易 OOM。核心在手机上同样按 50 夹（`CLIP_IMAGE_MOBILE_MAX_MB`）。
     */
    const val CLIP_IMAGE_DEFAULT_MB = 50
    const val CLIP_IMAGE_MAX_MB = 50

    /** 越界的单张上限夹到 1..50 */
    fun clampImageMb(v: Int): Int = v.coerceIn(1, CLIP_IMAGE_MAX_MB)

    /** 互传任意文件：自动接收上限与单文件上限（MB），默认值与范围同核心 `auto_accept_mb` / `file_max_mb` */
    const val TRANSFER_AUTO_ACCEPT_DEFAULT_MB = 20
    const val TRANSFER_FILE_MAX_DEFAULT_MB = 2048
    const val TRANSFER_MB_MAX = 2048

    private fun transferMb(o: JSONObject, key: String, default: Int): Int = o.optDouble(key).let { d ->
        if (d.isNaN()) default else d.coerceIn(-1e9, 1e9).toInt().coerceIn(1, TRANSFER_MB_MAX)
    }

    /**
     * 设备互联（设置里的 `clip`）；全关是缺省，不写出；提示方式与单张上限是缺省值时也不写出。
     * `text`（同步剪贴板）与 `files`（文件互传）缺省为开、开着不写出，只在总开关 `enabled` 开着时才生效。
     */
    data class Clip(
        val enabled: Boolean = false,
        val text: Boolean = true,
        val files: Boolean = true,
        val autoWrite: Boolean = false,
        val images: Boolean = false,
        val notify: ClipNotify = ClipNotify.FULL,
        val imageMaxMb: Int = CLIP_IMAGE_DEFAULT_MB,
        /** 手机上没有设置项，但要原样写回（设置整份覆盖，丢了就回到默认） */
        val autoAcceptMb: Int = TRANSFER_AUTO_ACCEPT_DEFAULT_MB,
        val fileMaxMb: Int = TRANSFER_FILE_MAX_DEFAULT_MB,
    ) {
        fun toJson(): JSONObject = JSONObject().put("enabled", enabled).put("auto_write", autoWrite).put("images", images).also {
            if (!text) it.put("text", false)
            if (!files) it.put("files", false)
            if (notify != ClipNotify.FULL) it.put("notify", notify.wire)
            if (imageMaxMb != CLIP_IMAGE_DEFAULT_MB) it.put("image_max_mb", imageMaxMb)
            if (autoAcceptMb != TRANSFER_AUTO_ACCEPT_DEFAULT_MB) it.put("auto_accept_mb", autoAcceptMb)
            if (fileMaxMb != TRANSFER_FILE_MAX_DEFAULT_MB) it.put("file_max_mb", fileMaxMb)
        }

        companion object {
            fun parse(o: JSONObject): Clip = Clip(
                enabled = o.optBoolean("enabled"),
                text = o.optBoolean("text", true),
                files = o.optBoolean("files", true),
                autoWrite = o.optBoolean("auto_write"),
                images = o.optBoolean("images"),
                notify = ClipNotify.of(o.optString("notify").ifEmpty { null }),
                imageMaxMb = o.optDouble("image_max_mb").let { d ->
                    if (d.isNaN()) CLIP_IMAGE_DEFAULT_MB else clampImageMb(d.coerceIn(-1e9, 1e9).toInt())
                },
                autoAcceptMb = transferMb(o, "auto_accept_mb", TRANSFER_AUTO_ACCEPT_DEFAULT_MB),
                fileMaxMb = transferMb(o, "file_max_mb", TRANSFER_FILE_MAX_DEFAULT_MB),
            )
        }
    }

    /** 内容开关改动：只改 content，其余设置原样（setSettings 是整份覆盖） */
    fun contentSwitchSteps(saved: Form, content: Content): List<Step> =
        listOf(Step.SetSettings(saved.copy(content = content).toSettingsJson()))

    /** 状态行的值：等确认身份或撞号时核心不同步，不能照阶段写「已是最新」 */
    fun statusValue(s: Status): String = when {
        s.needsIdentity -> "需要确认本机身份"
        s.duplicateDevice -> "需要给本机改号"
        s.errorKind == ErrorKind.UPDATE -> "需要更新清风输入法"
        s.errorKind == ErrorKind.NOTICE -> "稍后自动重试"
        else -> phaseText(s.phase)
    }

    /** 「立即同步」可点：总开关开着，且不在确认身份前、撞号时（核心会拒绝） */
    fun canSyncNow(s: Status): Boolean = s.enabled && !s.needsIdentity && !s.duplicateDevice

    fun pendingText(s: Status): String = if (s.pending == 0) "没有待上传的改动" else "${s.pending} 项改动待上传"

    /** 「上次成功」行的值 */
    fun lastOkText(lastOk: Long?, zone: ZoneId = ZoneId.systemDefault()): String =
        if (lastOk == null || lastOk <= 0) {
            "尚未同步过"
        } else {
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone).format(Instant.ofEpochSecond(lastOk))
        }

    // ───────────────────────────── 存储表单 ─────────────────────────────

    /** 默认同步间隔（分钟），与核心 DEFAULT_INTERVAL_MIN 一致 */
    const val DEFAULT_INTERVAL_MIN = 15

    /** 同步间隔上限（分钟），与核心 MAX_INTERVAL_MIN 一致 */
    const val MAX_INTERVAL_MIN = 24 * 60

    const val INTERVAL_DESC = "1 到 1440 分钟（24 小时）；本机有改动时会很快同步；学习数据最多每 30 分钟同步一次"

    /**
     * 同步设置的纯数据形态，对应核心 `SyncSettings`。**不含机密**。
     * [raw] 是读到的 settings 对象原文：写回时只改认识的字段，新版核心加的字段原样带回。
     */
    /**
     * 存储类型，对应核心 `Backend` 的 `type`。[UNKNOWN] 是新版本才有的类型（核心按 `#[serde(other)]` 读成它）：
     * 本机不认识它的参数，只读，只能重新配置或清除。
     */
    enum class BackendKind(val type: String, val label: String, val desc: String) {
        OFFICIAL("official", "官方同步", "用清风账号登录，空间由清风托管"),
        WEBDAV("webdav", "WebDAV", "坚果云、Nextcloud 等网盘"),
        S3("s3", "S3 兼容存储", "R2、阿里云 OSS 等对象存储"),
        UNKNOWN("", "未知存储类型", UNKNOWN_BACKEND_TEXT);

        companion object {
            /** 向导里可选的类型，按显示顺序 */
            val selectable: List<BackendKind> = listOf(OFFICIAL, WEBDAV, S3)

            /** 设置或配置文本里的 `type`；核心读不懂的类型报成 `unknown`，其余不认识的同样算 [UNKNOWN]；缺失按未设置的 WebDAV */
            fun of(type: String): BackendKind = when (type) {
                "", WEBDAV.type -> WEBDAV
                S3.type -> S3
                OFFICIAL.type -> OFFICIAL
                else -> UNKNOWN
            }
        }
    }

    /** 同步页主页面的形态 */
    enum class PageMode { UNKNOWN_BACKEND, SETUP, CONFIGURED }

    /**
     * 主页面走哪种形态。未知存储类型压过一切：降级后状态快照里可能还留着 joined=true、needs_identity，都不能信
     */
    fun pageMode(configured: Boolean, saved: Form): PageMode = when {
        saved.kind == BackendKind.UNKNOWN -> PageMode.UNKNOWN_BACKEND
        configured -> PageMode.CONFIGURED
        else -> PageMode.SETUP
    }

    /** 未知存储类型的摘要 */
    const val UNKNOWN_BACKEND_TEXT = "未知存储类型（需要更新版本）"

    /** 未知存储类型时主页面的说明 */
    const val UNKNOWN_BACKEND_HINT = "此版本不认识已保存的存储类型，可升级，或重新配置、清除"

    /** 未知存储类型时核心拒绝只改设置的回绝（wind_sync_ipc::BACKEND_UNKNOWN，整串比对、原文显示） */
    const val BACKEND_UNKNOWN = "这种存储类型需要更新版本的清风输入法，请升级，或重新配置存储"

    data class Form(
        val enabled: Boolean = false,
        val kind: BackendKind = BackendKind.WEBDAV,
        val wdUrl: String = "",
        val wdUser: String = "",
        val s3Endpoint: String = "",
        val s3Region: String = "",
        val s3Bucket: String = "",
        val s3Prefix: String = "",
        val s3AccessKeyId: String = "",
        val s3PathStyle: Boolean = false,
        /** 不校验存储服务的 HTTPS 证书（自签名证书的自建服务）。不算换位置，不要求重填密码 */
        val skipCertVerify: Boolean = false,
        val intervalMin: Int = DEFAULT_INTERVAL_MIN,
        /** 本机在设备名册里显示的名称；设备本地，不随同步传播 */
        val deviceName: String = "",
        /** 各类内容是否参与同步 */
        val content: Content = Content(),
        /** 剪贴板同步（不依赖存储） */
        val clip: Clip = Clip(),
        /** 官方同步的账号号与显示用的打码邮箱 */
        val officialAccountId: String = "",
        val officialAccount: String = "",
        val raw: String = "{}",
    ) {
        val s3: Boolean get() = kind == BackendKind.S3

        /** 选中后端的必填项是否全空；未知类型算已填（本机看不到它的参数） */
        val backendBlank: Boolean
            get() = when (kind) {
                BackendKind.S3 -> listOf(s3Endpoint, s3Bucket, s3AccessKeyId).all { it.isBlank() }
                BackendKind.WEBDAV -> wdUrl.isBlank() && wdUser.isBlank()
                BackendKind.OFFICIAL -> officialAccountId.isBlank()
                BackendKind.UNKNOWN -> false
            }

        /** `set_settings` 的入参。没启用且后端全空时不写后端（核心会拒绝空地址） */
        fun toSettingsJson(): String {
            val s = try { JSONObject(raw) } catch (e: JSONException) { JSONObject() }
            s.put("enabled", enabled)
            s.put("interval_min", intervalMin)
            s.put("device_name", deviceName.trim())
            if (skipCertVerify) s.put("skip_cert_verify", true) else s.remove("skip_cert_verify")
            // 全开是缺省，不写
            if (content != Content()) {
                s.put(
                    "content",
                    JSONObject().put("learned", content.learned).put("completion", content.completion).put("stats", content.stats)
                        .put("schemas", content.schemas).put("themes", content.themes).put("extensions", content.extensions),
                )
            } else {
                s.remove("content")
            }
            if (clip != Clip()) {
                s.put("clip", clip.toJson())
            } else {
                s.remove("clip")
            }
            // 旧版安卓页写过的范围开关，核心已不认
            s.remove("scope")
            if (kind == BackendKind.UNKNOWN) {
                // 只读：写回 unknown，核心会拒绝（BACKEND_UNKNOWN），不会落成空白 WebDAV
                s.put("backend", JSONObject().put("type", "unknown"))
            } else if (enabled || !backendBlank) {
                s.put(
                    "backend",
                    if (kind == BackendKind.OFFICIAL) {
                        JSONObject().put("type", "official")
                            .put("account_id", officialAccountId.trim())
                            .put("account", officialAccount.trim())
                    } else if (s3) {
                        JSONObject().put("type", "s3")
                            .put("endpoint", s3Endpoint.trim())
                            .put("region", s3Region.trim())
                            .put("bucket", s3Bucket.trim())
                            .put("prefix", s3Prefix.trim())
                            .put("access_key_id", s3AccessKeyId.trim())
                            .put("path_style", s3PathStyle)
                    } else {
                        JSONObject().put("type", "webdav").put("url", wdUrl.trim()).put("user", wdUser.trim())
                    },
                )
            } else {
                s.remove("backend")
            }
            return s.toString()
        }
    }

    /** 解析 `get_settings` 的回执（`{settings, has_secret}`，也接受裸 settings）；缺的字段按默认 */
    fun parseForm(json: String): Form = try {
        val root = JSONObject(json)
        val s = root.optJSONObject("settings") ?: root
        val interval = if (s.has("interval_min")) s.optInt("interval_min", DEFAULT_INTERVAL_MIN) else DEFAULT_INTERVAL_MIN
        var f = Form(
            enabled = s.optBoolean("enabled"),
            intervalMin = interval,
            deviceName = s.optString("device_name"),
            skipCertVerify = s.optBoolean("skip_cert_verify"),
            content = s.optJSONObject("content")?.let {
                Content(
                    it.optBoolean("learned", true), it.optBoolean("completion", true), it.optBoolean("stats", true),
                    it.optBoolean("schemas", true), it.optBoolean("themes", true), it.optBoolean("extensions", true),
                )
            } ?: Content(),
            clip = s.optJSONObject("clip")?.let(Clip::parse) ?: Clip(),
            raw = s.toString(),
        )
        val b = s.optJSONObject("backend")
        when (b?.let { BackendKind.of(it.optString("type")) }) {
            null -> {}
            BackendKind.WEBDAV -> f = f.copy(wdUrl = b.optString("url"), wdUser = b.optString("user"))
            BackendKind.UNKNOWN -> f = f.copy(kind = BackendKind.UNKNOWN)
            BackendKind.OFFICIAL -> f = f.copy(
                kind = BackendKind.OFFICIAL,
                officialAccountId = b.optString("account_id"),
                officialAccount = b.optString("account"),
            )
            BackendKind.S3 -> f = f.copy(
                kind = BackendKind.S3,
                s3Endpoint = b.optString("endpoint"),
                s3Region = b.optString("region"),
                s3Bucket = b.optString("bucket"),
                s3Prefix = b.optString("prefix"),
                s3AccessKeyId = b.optString("access_key_id"),
                s3PathStyle = b.optBoolean("path_style"),
            )
        }
        f
    } catch (e: JSONException) {
        Form()
    }

    /** 存储地址的规范写法（同核心 normalize_url）：去首尾空白与末尾的 `/` */
    fun normalizeUrl(url: String): String = url.trim().trimEnd('/')

    /**
     * 存储位置是否变了，与核心 runner.rs 的 backend_fingerprint 同一规则：比类型、地址（去末尾 `/`）与账号
     * （WebDAV 用户名；S3 桶与 Access Key ID），区域、前缀、寻址方式不算。核心在位置变化时会清掉已存的密码；旧位置全空不算
     */
    fun backendLocationChanged(old: Form, new: Form): Boolean = !old.backendBlank && backendFingerprint(old) != backendFingerprint(new)

    private fun backendFingerprint(f: Form): List<String> = when (f.kind) {
        BackendKind.OFFICIAL -> listOf("official", f.officialAccountId.trim())
        BackendKind.S3 -> listOf("s3", normalizeUrl(f.s3Endpoint), f.s3Bucket.trim(), f.s3AccessKeyId.trim())
        BackendKind.WEBDAV -> listOf("webdav", normalizeUrl(f.wdUrl), f.wdUser.trim())
        BackendKind.UNKNOWN -> listOf("unknown")
    }

    /** 向导第 1 步的初始表单：已保存的存储；未配置或未知类型（不能编辑）默认选官方同步 */
    fun wizardForm(saved: Form): Form =
        if (saved.kind == BackendKind.UNKNOWN || saved.backendBlank) {
            saved.copy(kind = BackendKind.OFFICIAL, wdUrl = "", wdUser = "", officialAccountId = "", officialAccount = "")
        } else {
            saved
        }

    /**
     * 本机留有可清除的同步配置：机密或已存的存储设置。不看设备号：手机端核心在从未配置时也会按型号派生设备号
     * （wind-mobile 的 same_model_phones_get_readable_ids 加入前就断言了它）
     */
    fun hasResidue(hasSecret: Boolean, saved: Form): Boolean = hasSecret || !saved.backendBlank

    /** 未加入但留有配置时，向导区首行的说明 */
    fun residueText(saved: Form): String =
        if (saved.backendBlank) "本机留有部分同步配置，可重新配置或清除" else "${storageBrief(saved)} · 未加入同步"

    /** 向导里改了存储位置时，密码框下的提示 */
    const val RELOCATED_HINT = "已更换存储位置，需重新填写密码"

    /** 同上时密码框的占位 */
    const val RELOCATED_PLACEHOLDER = "新位置的密码"

    /** 改了已保存的存储位置、密码框还空着：显示 [RELOCATED_HINT] */
    fun relocatedWithoutSecret(saved: Form, new: Form, secret: String): Boolean =
        secret.isEmpty() && backendLocationChanged(saved, new)

    const val SKIP_CERT_LABEL = "跳过证书验证"
    const val SKIP_CERT_ON = "已跳过：无法确认连到的是你的服务器"

    /** 勾选「跳过证书验证」后的提示 */
    const val SKIP_CERT_WARN = "跳过后无法确认连到的是不是你的服务器，存储密码可能被冒充者截获；同步内容仍在本机加密。只在自建服务用自签名证书时打开。"

    /** 遮蔽名字或账号：保留首字符，邮箱保留域名（与官方同步的 `a***@example.com` 一致） */
    fun maskWord(s: String): String {
        val t = s.trim()
        fun mask(w: String) = if (w.isEmpty()) "" else "${w.first()}***"
        val at = t.indexOf('@')
        return if (at > 0) mask(t.substring(0, at)) + t.substring(at) else mask(t)
    }

    /** 遮蔽地址：协议与主机原样显示，路径各段只留首字符，去掉账号密码与查询串 */
    fun maskUrl(url: String): String {
        val u = url.trim()
        val scheme = if ("://" in u) u.substringBefore("://") else ""
        val rest = u.substringAfter("://", u).split('?', '#').first()
        val authority = rest.substringBefore('/')
        val path = if ('/' in rest) rest.substringAfter('/') else ""
        val sb = StringBuilder()
        if (scheme.isNotEmpty()) sb.append(scheme).append("://")
        sb.append(authority.substringAfterLast('@'))
        if (path.isNotEmpty()) path.split('/').forEach { sb.append('/').append(maskWord(it)) }
        return sb.toString()
    }

    /** 向导区的存储摘要：类型与主机（S3 另带桶名），不含路径；桶名遮蔽 */
    fun storageBrief(f: Form): String = when {
        f.kind == BackendKind.UNKNOWN -> UNKNOWN_BACKEND_TEXT
        f.backendBlank -> "未设置"
        f.kind == BackendKind.OFFICIAL -> officialLabel(f)
        f.s3 -> "S3 · ${urlHost(f.s3Endpoint)} · ${maskWord(f.s3Bucket)}"
        else -> "WebDAV · ${urlHost(f.wdUrl)}"
    }

    /** 服务器卡已配置时的标题：「已配置 · 官方同步 / WebDAV / S3」 */
    fun serverTitle(f: Form): String = "已配置 · " + when {
        f.kind == BackendKind.OFFICIAL -> "官方同步"
        f.s3 -> "S3"
        else -> "WebDAV"
    }

    /** 服务器卡已配置时的副标题（存储信息）；官方同步没有账号时为空，非官方跳过证书验证时末尾标出 */
    fun serverSubtitle(f: Form): String {
        val base = when {
            f.kind == BackendKind.OFFICIAL -> f.officialAccount.trim().let { if (it.isEmpty()) "" else "账号 $it" }
            f.s3 -> "${maskUrl(f.s3Endpoint)} · ${maskWord(f.s3Bucket)}" +
                f.s3Prefix.trim().trim('/').let { if (it.isEmpty()) "" else maskUrl("/$it") }
            else -> "${maskUrl(f.wdUrl)} · 用户 ${maskWord(f.wdUser)}"
        }
        return if (f.skipCertVerify && f.kind != BackendKind.OFFICIAL) "$base · 跳过证书验证" else base
    }

    private fun officialLabel(f: Form): String = f.officialAccount.trim().let { if (it.isEmpty()) "官方同步" else "官方同步 · $it" }

    /** 地址里的主机（含端口）；不像地址的原样返回 */
    fun urlHost(url: String): String {
        val u = url.trim()
        val rest = u.substringAfter("://", u)
        val host = rest.split('/', '?', '#').first()
        return host.substringAfterLast('@')
    }

    /** 存储区的摘要：类型与地址；跳过证书验证时标出来 */
    fun storageSummary(f: Form): String {
        val base = when {
            f.kind == BackendKind.UNKNOWN -> return UNKNOWN_BACKEND_TEXT
            f.backendBlank -> "未设置"
            f.kind == BackendKind.OFFICIAL -> officialLabel(f)
            f.s3 -> "S3 · ${maskUrl(f.s3Endpoint)} · ${maskWord(f.s3Bucket)}" +
                f.s3Prefix.trim().trim('/').let { if (it.isEmpty()) "" else maskUrl("/$it") }
            else -> "WebDAV · ${maskUrl(f.wdUrl)} · 用户 ${maskWord(f.wdUser)}"
        }
        // 官方同步不用这个开关
        return if (f.skipCertVerify && !f.backendBlank && f.kind != BackendKind.OFFICIAL) "$base · 跳过证书验证" else base
    }

    /** 本次要提交的 `set_secret` 参数；**空的不发**（留空 = 不修改）。WebDAV 密码与 S3 secret 共用 password 字段 */
    fun secretArgs(secret: String): String? =
        if (secret.isEmpty()) null else JSONObject().put("password", secret).toString()

    /** 机密输入框的占位：只反映「本机有没有」，从不带内容 */
    fun secretPlaceholder(hasSecret: Boolean, savedBackend: Boolean): String = when {
        hasSecret -> "已保存，留空则不修改"
        // 只存了密码、还没同步密钥时 has_secret 也为假
        savedBackend -> "如已保存过密码可留空"
        else -> "未设置"
    }

    /** 把输入的间隔收成合法整数（1 分钟到 24 小时）；不是数字时用默认值 */
    fun clampInterval(v: Double): Int {
        if (v.isNaN() || v.isInfinite()) return DEFAULT_INTERVAL_MIN
        return Math.round(v).coerceIn(1L, MAX_INTERVAL_MIN.toLong()).toInt()
    }

    fun clampInterval(text: String): Int = clampInterval(text.trim().toDoubleOrNull() ?: Double.NaN)

    /** 键盘弹出时两轮同步的最小间隔（秒）：取 `get_settings` 回执里的同步间隔，夹到 1–1440 分钟 */
    fun intervalSecs(settingsJson: String): ULong =
        clampInterval(parseForm(settingsJson).intervalMin.toDouble()).toULong() * 60uL

    /** 同步间隔改了才要保存：返回带新间隔的表单，其余原样 */
    fun intervalChange(saved: Form, v: Double): Form? {
        val n = clampInterval(v)
        return if (n != saved.intervalMin) saved.copy(intervalMin = n) else null
    }

    // ───────────────────────────── 命令步骤 ─────────────────────────────

    /** 一步调用：写设置 / 发命令 / 读状态。界面在后台线程依次执行，遇错即停 */
    sealed interface Step {
        data class SetSettings(val json: String) : Step
        data class Command(val op: String, val args: String = "{}") : Step
        object ReadStatus : Step {
            override fun toString() = "ReadStatus"
        }
    }

    /** 步骤序列或不能执行的原因 */
    sealed interface Plan {
        data class Run(val steps: List<Step>) : Plan
        data class Invalid(val reason: String) : Plan
    }

    /** 保存序列：**先写设置，再 `set_secret` / `test_connection`**。核心在位置变化时会清掉已存密码，顺序反了新密码会被清掉 */
    fun saveSteps(settings: Form, cmds: List<Step.Command>): List<Step> = listOf(Step.SetSettings(settings.toSettingsJson())) + cmds

    /** 官方同步登录：[expect] 是要求登录的账号（重新登录、导入配置文本）。默认 `app` 方式（回跳 App），兜底用 `device`（验证码） */
    fun loginStartSteps(expect: String?, method: String = "app"): List<Step> {
        val args = JSONObject().put("method", method)
        expect?.takeIf { it.isNotEmpty() }?.let { args.put("expect_account", it) }
        return listOf(Step.Command("login_start", args.toString()))
    }

    /**
     * 登录成功后：存设置（启用、切到这个账号）→ 测试连接 → 读状态。
     * [keepEnabled] 只在重新登录而总开关是关的时候传 true：只把新账号写回，开关原样、不测连接、不读状态，
     * 同步保持关闭；调用方之后自己刷新状态
     */
    fun bindSteps(form: Form, accountId: String, account: String, keepEnabled: Boolean = false): List<Step> {
        val f = form.copy(
            kind = BackendKind.OFFICIAL,
            officialAccountId = accountId,
            officialAccount = account,
            enabled = if (keepEnabled) form.enabled else true,
            // 官方同步不用这个开关
            skipCertVerify = false,
        )
        return if (keepEnabled) listOf(Step.SetSettings(f.toSettingsJson())) else saveSteps(f, listOf(Step.Command("test_connection"))) + Step.ReadStatus
    }

    /** 总开关：只改启用开关，存储设置、密钥与远端数据都保留 */
    fun masterSwitchSteps(saved: Form, on: Boolean): List<Step> = listOf(Step.SetSettings(saved.copy(enabled = on).toSettingsJson()))

    private fun flag(json: String, key: String): Boolean = try {
        JSONObject(json).optBoolean(key)
    } catch (e: JSONException) {
        false
    }

    /** 测试连接回执的提示 */
    fun connectionText(reply: String): String = when {
        !flag(reply, "remote_initialized") -> "连接成功，存储里还没有同步库，下一步生成同步密钥"
        flag(reply, "joined") -> "连接成功，本机已加入"
        else -> "连接成功，存储里已有同步库，下一步粘贴同步密钥加入"
    }

    /** 生成同步密钥并建库。单发：后面再带一步的话，那一步失败会连同回执里的密钥一起丢掉 */
    fun createKeySteps(): List<Step> = listOf(Step.Command("create_key"))

    /** 粘贴同步密钥加入，之后读一次状态（看是否待确认身份）。格式整理交给核心，原样转发 */
    fun importKeySteps(key: String): Plan =
        if (key.isBlank()) {
            Plan.Invalid("请粘贴同步密钥")
        } else {
            Plan.Run(listOf(Step.Command("import_key", JSONObject().put("key", key).toString()), Step.ReadStatus))
        }

    /** 回执里的同步密钥；空串当作没有 */
    fun keyFromReply(json: String): String? = try {
        JSONObject(json).optString("key").ifEmpty { null }
    } catch (e: JSONException) {
        null
    }

    /** 同步密钥相关的失败文案：密钥不对原样显示，其余带上动作名 */
    fun keyErrorText(label: String, e: String): String = if (e.trim() == WRONG_KEY) WRONG_KEY else failureText(label, e).first

    /** 同步密钥按组分两行显示（前 7 组一行），手机屏一行放不下整串 */
    fun keyLines(key: String): String {
        val groups = key.split('-')
        if (groups.size <= 7) return key
        return groups.take(7).joinToString("-") + "\n" + groups.drop(7).joinToString("-")
    }

    /** 遮住的同步密钥：固定一串圆点，不透露长度与分组 */
    fun maskKey(@Suppress("UNUSED_PARAMETER") key: String): String = KEY_MASK

    private const val KEY_MASK = "••••••••••••••••••••"

    /** 核心在建库时远端已有同步库的报错（片段与整句） */
    const val REMOTE_TAKEN = "远端已有同步库"
    const val REMOTE_TAKEN_MSG = "远端已有同步库，请粘贴同步密钥加入"

    /** 核心在加入时远端还没有同步库的报错 */
    const val REMOTE_EMPTY = "远端还没有同步库"

    /** 核心对密钥不对的报错 */
    const val WRONG_KEY = "同步密钥不对"

    const val KEY_ACK = "我已保存同步密钥"
    const val KEY_PLACEHOLDER = "粘贴同步密钥"
    const val RESET_DESC = "清空远端数据并换新同步密钥"
    const val RESET_WARN = "这会删除远端存储里全部同步数据（含其他设备上传的内容），以本机当前数据重新上传，并生成新的同步密钥。其他设备需要用新密钥重新加入。此操作不可撤销。"
    const val MASS_DELETE_WARN = "这些文件在本机看似被删除。确认后，这些删除会同步到所有设备，其他设备上对应的文件也会被删掉。请确认不是误操作。"
    const val REMOVE_DEVICE_WARN = "移除后该设备的同步记录会从存储中删除。若该设备仍在使用，下次同步时会重新出现；要彻底阻止，请重置远端（会生成新的同步密钥）。"
    const val INTRO = "在多台设备间同步配置与词库"
    const val LINK_IMPORT_DESC = "粘贴其他设备的配置文本"
    const val MASS_DELETE_DESC = "确认后这些删除会同步到所有设备"
    const val CONFLICT_TITLE = "冲突"
    const val CONFLICT_INFO = "两台设备改了同一个文件，另一份已另存为文件名含 .conflict- 的副本。请比对后手动保留需要的一份并删除另一份。"

    fun conflictDesc(n: Int): String = "有 $n 个冲突副本，请手动处理"

    fun removeDeviceArgs(id: String): String = JSONObject().put("dev", id).put("confirm", true).toString()


    /** 「重置远端」要照打的文字 */
    const val RESET_CONFIRM_WORD = "重置远端"

    /** 照打的文字对上了才放行重置（忽略首尾空白） */
    fun resetWordOk(typed: String): Boolean = typed.trim() == RESET_CONFIRM_WORD

    /** 「重置远端」按钮可点：确认词对上、指定的密钥（可空）合法、没有命令在途 */
    fun resetReady(typed: String, key: String, busy: Boolean): Boolean =
        !busy && resetWordOk(typed) && SyncKeyModel.resetKeyCheck(key) is SyncKeyModel.Check.Ok

    const val RESET_INTRO = "清空远端数据，以本机数据重建并换新密钥"
    const val RESET_CONFIRM_TEXT = "远端的全部同步数据将被删除，不可撤销。"
    const val RESET_DONE = "远端已重置，请保存新的同步密钥"

    /** 清除同步配置：本机回到未配置，不动词库、学习数据与远端 */
    fun clearConfigSteps(): List<Step> = listOf(Step.Command("clear_config", JSONObject().put("confirm", true).toString()))

    /** 清除超时：核心仍在清除，结果未知（wind_sync_ipc::CLEAR_UNKNOWN，整串比对） */
    const val CLEAR_UNKNOWN = "清除仍在进行，结果未知，请稍后刷新同步状态"

    /** 清除失败的文案与是否只是提示：结果未知、正忙不算失败 */
    fun clearFailure(e: String): Pair<String, Boolean> =
        if (e.trim() == CLEAR_UNKNOWN) CLEAR_UNKNOWN to true else failureText("清除同步配置", e)

    const val CLEAR_WHAT = "将清除本机的同步设置、存储密码、同步密钥、设备号与同步状态，恢复到未配置。"
    const val CLEAR_KEEP = "本机词库与学习数据、远端存储里的数据都不会动；之后可重新配置或从配置文本导入。"

    // ───────────────────────────── 向导 ─────────────────────────────

    enum class WizStep {
        STORAGE, TEST,
        /** 官方同步代替测试连接：登录清风账号，成功后存设置、测连接 */
        LOGIN,
        /** 选要同步的内容：连上存储、看清云端有什么之后，第一次同步之前定下来 */
        CONTENT,
        KEY, IDENTITY, DONE;

        /**
         * 标题里的「n / 5」；完成页不编号。[contentFirst]：内容步排在同步密钥之前（远端还没有库、或本机已加入）；
         * 否则先粘贴密钥、看到云端有什么，再选内容、确认身份。
         */
        fun number(contentFirst: Boolean): Int? = when (this) {
            STORAGE -> 1
            TEST, LOGIN -> 2
            CONTENT -> if (contentFirst) 3 else 4
            KEY -> if (contentFirst) 4 else 3
            IDENTITY -> if (contentFirst) 4 else 5
            DONE -> null
        }
    }

    private fun identityOrDone(needs: Boolean) = if (needs) WizStep.IDENTITY else WizStep.DONE

    /**
     * 当前步骤成功后去哪一步。[joined] 是测试连接时本机已加入（重新配置）；[mode] 是第 3 步的做法：
     * 生成同步密钥为 "init"（首台设备，核心自动确认身份，跳过确认身份），粘贴加入为 "import"；第 1 步选了官方同步为 "official"；
     * 测试通过时远端还没有同步库为 "empty"。
     *
     * 内容步在第一次同步之前：远端没有库时先选内容再生成密钥（此时还没有密钥，同步不会开跑）；
     * 加入已有库时先粘贴密钥、看到云端有什么，再选内容；内容步选完去哪由界面状态记着。
     */
    fun nextStep(step: WizStep, joined: Boolean, mode: String, needsIdentity: Boolean): WizStep = when (step) {
        WizStep.STORAGE -> if (mode == "official") WizStep.LOGIN else WizStep.TEST
        WizStep.TEST, WizStep.LOGIN -> if (joined || mode == "empty") WizStep.CONTENT else WizStep.KEY
        WizStep.KEY -> if (mode == "init") WizStep.DONE else WizStep.CONTENT
        WizStep.CONTENT -> identityOrDone(needsIdentity)
        WizStep.IDENTITY, WizStep.DONE -> WizStep.DONE
    }

    /** 「上一步」的去处：同步密钥生效之后、连接通过之后就回不去了 */
    fun backStep(step: WizStep): WizStep? = when (step) {
        WizStep.TEST, WizStep.LOGIN, WizStep.KEY -> WizStep.STORAGE
        else -> null
    }

    /** 向导每一步页顶：加重的「第 N/5 步 · 步骤名」、一句短说明、ⓘ 里的长说明（可空） */
    data class WizHead(val heading: String, val lead: String?, val info: String?)

    fun wizHead(step: WizStep, contentFirst: Boolean, fromLink: Boolean, remoteInit: Boolean, reconfigure: Boolean): WizHead {
        val (title, lead, info) = when (step) {
            WizStep.STORAGE -> Triple(
                "连接存储",
                "同步数据在本机加密后存到你选的存储",
                if (reconfigure) WIZ_INFO_RECONFIGURE else WIZ_INFO_FIRST,
            )
            WizStep.LOGIN -> Triple("登录清风账号", "同步数据仍在本机加密后才上传", null)
            WizStep.TEST -> Triple("测试连接", "保存存储设置并检查能否连上", WIZ_INFO_TEST)
            WizStep.CONTENT -> Triple("同步内容", "词库、短语和设置始终同步", null)
            WizStep.KEY -> if (remoteInit) {
                Triple("加入同步库", "粘贴其他设备上的同步密钥", WIZ_INFO_JOIN)
            } else {
                Triple(if (fromLink) "创建同步库" else "生成同步密钥", "存储里还没有同步库", WIZ_INFO_CREATE)
            }
            WizStep.IDENTITY -> Triple("本机身份", "选择本机以什么身份加入", WIZ_INFO_IDENTITY)
            WizStep.DONE -> Triple("设置完成", null, null)
        }
        val n = step.number(contentFirst)
        return WizHead(if (n == null) title else "第 $n/5 步 · $title", lead, info)
    }

    /**
     * 向导底部主按钮的文字；null = 没有主按钮（登录步成功后自动往下走）。
     * 远端没有库、还没生成密钥时，主按钮就是「生成 / 建库」本身；生成后要勾「已保存」才能下一步。
     */
    fun wizPrimaryText(step: WizStep, remoteInit: Boolean, hasNewKey: Boolean, ownKey: Boolean, fromLink: Boolean): String? = when (step) {
        WizStep.LOGIN -> null
        WizStep.IDENTITY -> "确定"
        WizStep.DONE -> "完成"
        WizStep.KEY -> when {
            remoteInit || hasNewKey -> "下一步"
            fromLink -> "创建同步库"
            ownKey -> "用这把密钥建库"
            else -> "生成同步密钥"
        }
        else -> "下一步"
    }

    fun wizPrimaryEnabled(
        step: WizStep,
        busy: Boolean,
        testOk: Boolean,
        remoteInit: Boolean,
        hasNewKey: Boolean,
        keyAck: Boolean,
        idLoaded: Boolean,
    ): Boolean = !busy && when (step) {
        WizStep.TEST -> testOk
        WizStep.LOGIN -> false
        WizStep.KEY -> remoteInit || !hasNewKey || keyAck
        WizStep.IDENTITY -> idLoaded
        else -> true
    }

    /** 「上一步」：有上一步可回、且没在显示刚生成的密钥（那时只能往前） */
    fun wizShowBack(step: WizStep, hasNewKey: Boolean): Boolean = backStep(step) != null && !hasNewKey

    const val WIZ_INFO_FIRST = "按 5 步完成配置：连接存储、测试连接、选择同步内容、设置同步密钥、确认本机身份。"
    const val WIZ_INFO_RECONFIGURE =
        "重新走一遍配置，用来修改存储地址、账号密码或换到另一个存储。表单已填入当前存储，密码留空则沿用；点「下一步」即保存存储设置。"
    const val WIZ_INFO_TEST = "检查能否连上、存储里有没有同步数据。连不上时点「上一步」检查地址与密码，或稍后重试。"
    const val WIZ_INFO_CREATE = "同步数据在本机用同步密钥加密后才上传，存储服务看不到内容。生成后本机就是第一台设备，其他设备加入时粘贴这串密钥。"
    const val WIZ_INFO_JOIN = "存储里已有同步库。在其他设备的「同步与互联」→「同步密钥」里复制密钥。"
    const val WIZ_INFO_IDENTITY = "存储里已有设备。确认之前本机不会同步。"
    const val WIZ_TEST_FAILED = "连不上：点「上一步」检查地址与密码"
    const val WIZ_LINK_KEY_NOTE = "已按配置文本填好，可修改；清空则随机生成"
    const val OFFICIAL_SHORT = "下一步会在浏览器登录清风账号"
    const val OWN_KEY_DESC = "不随机生成，粘贴一把已有的"
    const val KEY_NEW_TITLE = "新的同步密钥"

    /** 身份选项的副标题（向导第 4 步与确认身份共用） */
    const val ID_MINE_DESC = "沿用原设备号与组，以组内设置为准"
    fun idNewDeviceDesc(myId: String): String = "改用新设备号（如 $myId-2），单独成组"
    const val ID_RESTORE_DESC = "沿用它的设备号与组，以组内设置为准"
    const val ID_JOIN_DESC = "以组内设置为准"
    const val ID_NEW_GROUP_DESC = "单独成组，保留本机设置"
    const val ID_INTRO = "确认之前本机不会同步"
    const val ID_INFO = "本机已加入同步，但还没确认身份。选择本机以什么身份加入：沿用原来的设备、加入已有组，或单独成组。"

    /** 完成页的一句话，按从哪一步结束区分 */
    fun doneText(from: WizStep, mode: String): String = when {
        from == WizStep.KEY && mode == "init" -> "同步已开启。本机是第一台设备，其他设备加入时粘贴刚才的同步密钥即可。"
        from == WizStep.LOGIN && mode == "relogin_off" -> "已重新登录。同步仍处于关闭状态，需要时在状态区打开。"
        from == WizStep.LOGIN && mode == "relogin" -> "已重新登录，同步会继续。"
        from == WizStep.TEST || from == WizStep.LOGIN || from == WizStep.CONTENT -> "本机此前已加入，同步已重新开启。"
        from == WizStep.IDENTITY -> "已确认本机身份，同步会在后台开始。"
        else -> "已加入同步库，同步会在后台开始。"
    }

    /** 第 1 步的校验：要有存储地址；换了位置、或此前没有存储参数又没存过机密时要填密码。返回错误，null = 通过 */
    fun checkWizardStorage(saved: Form, new: Form, hasSecret: Boolean, secret: String): String? {
        // 官方同步没有地址与密码，登录代替
        if (new.kind == BackendKind.OFFICIAL) return null
        if (new.backendBlank) return "请填写存储地址"
        val need = backendLocationChanged(saved, new) || (saved.backendBlank && !hasSecret)
        if (secret.isEmpty() && need) return if (new.s3) "请填写 Secret" else "请填写密码"
        return null
    }

    /** 第 2 步：存设置（启用）→ 存密码 → 测试连接 → 读状态（看是否待确认身份）。官方同步从不发密码，同 [bindSteps] */
    fun wizardTestSteps(form: Form, secret: String): List<Step> {
        if (form.kind == BackendKind.OFFICIAL) return bindSteps(form, form.officialAccountId, form.officialAccount)
        // 未知存储类型不发机密：本机不知道它要什么凭据
        val sec = if (form.kind == BackendKind.UNKNOWN) null else secretArgs(secret)
        val cmds = listOfNotNull(sec?.let { Step.Command("set_secret", it) }) + Step.Command("test_connection")
        return saveSteps(form.copy(enabled = true), cmds) + Step.ReadStatus
    }

    /** 第 3 步：远端为空时生成同步密钥（不看输入框），已有时粘贴同步密钥加入 */
    fun wizardKeySteps(remoteInitialized: Boolean, key: String, ownKey: Boolean = false): Plan = when {
        remoteInitialized -> importKeySteps(key)
        !ownKey -> Plan.Run(createKeySteps())
        else -> when (val c = SyncKeyModel.precheck(key)) {
            is SyncKeyModel.Check.Bad -> Plan.Invalid(c.reason)
            is SyncKeyModel.Check.Ok -> Plan.Run(listOf(Step.Command("create_key", SyncKeyModel.createKeyArgs(c.key))))
        }
    }

    /** 建库步用不用输入框里的密钥：手动选了「使用已有密钥」，或来自配置文本且框里有密钥（清空则随机） */
    fun useOwnKey(chosen: Boolean, fromLink: Boolean, key: String): Boolean = chosen || (fromLink && key.isNotBlank())

    /** 测试连接失败后能否「重试」（不再带密码）：这次没发新密码，或 set_secret（第 [secretStep] 步）已成功 */
    fun canRetryTest(secretStep: Int?, failedAt: Int): Boolean = secretStep == null || failedAt > secretStep

    // ───────────────────────────── 设备与分组 ─────────────────────────────

    /** 设备名称上限（字符数，与核心对齐） */
    const val DEVICE_NAME_MAX = 64

    /** 设备号长度上限（与核心对齐） */
    const val DEVICE_ID_MAX = 24

    /** 组名长度上限（与核心对齐） */
    const val GROUP_NAME_MAX = 64

    /** 本机所属的设备类别：核心（runner.rs 的 class_of_platform）只把 android 算作手机 */
    /** 移动端平台：与核心 runner.rs 的 class_of_platform 一致（鸿蒙的电脑形态 harmonyos_pc 跑的也是手机端那套） */
    private val MOBILE_PLATFORMS = setOf("android", "harmonyos", "harmonyos_pc")

    fun isSameClass(platform: String): Boolean = platform in MOBILE_PLATFORMS

    data class Device(
        val id: String,
        val name: String = "",
        val platform: String = "",
        val appVersion: String = "",
        val lastSeen: Long = 0,
        val isSelf: Boolean = false,
        /** false = 设备信息解不开（别的密钥写的或已损坏），名称为空 */
        val readable: Boolean = true,
        val group: String = "",
        val groupName: String = "",
        /** 核心给的可否移除：本机与（未确认身份时）同号的条目不可移除；缺字段按不可移除 */
        val removable: Boolean = false,
        /** 该设备版本比本机旧（核心给的 outdated），需要更新 */
        val outdated: Boolean = false,
    ) {
        val title: String get() = if (readable && name.isNotBlank()) name else "未知设备（无法解密）"

        /** 副标题：平台 · 版本 · 最后在线；不可读的设备没有平台与版本 */
        fun detail(today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
            val parts = mutableListOf<String>()
            if (readable) {
                parts += platformText(platform)
                if (appVersion.isNotEmpty()) parts += "v" + appVersion.removePrefix("v")
                if (outdated) parts += "需要更新"
            }
            parts += lastSeenText(lastSeen, today, zone)
            return parts.joinToString(" · ")
        }
    }

    fun platformText(p: String): String = when (p) {
        "windows" -> "Windows"
        "macos" -> "macOS"
        "linux" -> "Linux"
        "android" -> "Android"
        "harmonyos" -> "HarmonyOS"
        "harmonyos_pc" -> "HarmonyOS 电脑"
        "ios" -> "iOS"
        "" -> "未知平台"
        else -> p
    }

    /** 「最后在线」：今天 / 昨天带时分，更早显示日期；ts <= 0 视为未知 */
    fun lastSeenText(ts: Long, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
        if (ts <= 0) return "最后在线未知"
        val t = Instant.ofEpochSecond(ts).atZone(zone)
        val hm = DateTimeFormatter.ofPattern("HH:mm")
        return when (ChronoUnit.DAYS.between(t.toLocalDate(), today)) {
            0L -> "今天 ${hm.format(t)}"
            1L -> "昨天 ${hm.format(t)}"
            else -> DateTimeFormatter.ofPattern("yyyy-MM-dd").format(t)
        }
    }

    /** 解析 `list_devices` 回执；本机排最前，其余按最后在线从新到旧 */
    fun parseDevices(json: String): List<Device> = try {
        val arr: JSONArray = JSONObject(json).optJSONArray("devices") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Device(
                id = o.optString("id"),
                name = o.optString("name"),
                platform = o.optString("platform"),
                appVersion = o.optString("app_version"),
                lastSeen = o.optLong("last_seen"),
                isSelf = o.optBoolean("is_self"),
                readable = o.optBoolean("readable", true),
                group = o.optString("group"),
                groupName = o.optString("group_name"),
                removable = o.optBoolean("removable"),
                outdated = o.optBoolean("outdated"),
            )
        }.filter { it.id.isNotEmpty() }.sortedWith(selfThenRecent)
    } catch (e: JSONException) {
        emptyList()
    }

    private val selfThenRecent = compareByDescending<Device> { it.isSelf }.thenByDescending { it.lastSeen }

    data class Group(
        val id: String,
        /** 组内第一个非空组名；没有就用组号 */
        val name: String,
        val devices: List<Device>,
        val isMine: Boolean,
    )

    /** 按组归并设备：本组在前，其余组按组内最近活跃从新到旧；组内本机在前，其余同样按最近活跃 */
    fun groupDevices(devs: List<Device>, myGroup: String): List<Group> {
        val byId = LinkedHashMap<String, MutableList<Device>>()
        for (d in devs) byId.getOrPut(d.group) { mutableListOf() }.add(d)
        return byId.map { (id, list) ->
            val name = list.firstOrNull { it.groupName.isNotEmpty() }?.groupName ?: id
            Group(id, name, list.sortedWith(selfThenRecent), id == myGroup)
        }.sortedWith(
            compareByDescending<Group> { it.isMine }.thenByDescending { g -> g.devices.maxOfOrNull { it.lastSeen } ?: 0L },
        )
    }

    /** 本机区「同步组」的值：组名（没有就用组号）· N 台设备；名册还没到时不写台数 */
    fun groupLine(group: String, groupName: String, devs: List<Device>): String {
        val name = groupName.ifEmpty { group }
        val n = groupDevices(devs, group).firstOrNull { it.id == group }?.devices?.size ?: 0
        return if (n == 0) name else "$name · $n 台设备"
    }

    /** 「加入已有组」可选的组：与本机同类设备所在的其他组（不含本组、无组号的） */
    fun joinableGroups(myGroup: String, devs: List<Device>): List<Group> =
        groupDevices(devs.filter { it.readable && isSameClass(it.platform) }, myGroup)
            .filter { it.id.isNotEmpty() && it.id != myGroup }

    // ───────────────────────────── 本机身份 ─────────────────────────────

    /** 确认本机身份时可选的做法 */
    sealed interface IdentityChoice {
        /** 恢复为远端已有的某台设备（设备号） */
        data class Restore(val dev: String) : IdentityChoice
        object NewDevice : IdentityChoice {
            override fun toString() = "NewDevice"
        }

        /** 加入已有的组（组号） */
        data class Join(val group: String) : IdentityChoice
        object NewGroup : IdentityChoice {
            override fun toString() = "NewGroup"
        }
    }

    const val SAME_ID_RESTORE = "restore"
    const val SAME_ID_NEW_DEVICE = "new_device"

    /**
     * 身份选项与默认项。远端已有本机设备号 → 恢复或另作新设备，默认项按核心的 [sameIdDefault]
     * （设备号由型号派生时同号多半是另一台同型号设备，默认作为新设备，免得顶替它）；
     * 否则列出同类（android）设备可恢复、它们所在的组可加入、或新建组，默认新建组。
     */
    fun identityOptions(
        myId: String,
        devs: List<Device>,
        sameIdDefault: String = SAME_ID_NEW_DEVICE,
    ): Pair<List<IdentityChoice>, IdentityChoice> {
        if (devs.any { it.readable && it.id == myId }) {
            val restore = IdentityChoice.Restore(myId)
            val default = if (sameIdDefault == SAME_ID_NEW_DEVICE) IdentityChoice.NewDevice else restore
            return listOf(restore, IdentityChoice.NewDevice) to default
        }
        val same = devs.filter { it.readable && isSameClass(it.platform) }.sortedByDescending { it.lastSeen }
        val opts = mutableListOf<IdentityChoice>()
        same.mapTo(opts) { IdentityChoice.Restore(it.id) }
        groupDevices(same, "").filter { it.id.isNotEmpty() }.mapTo(opts) { IdentityChoice.Join(it.id) }
        opts += IdentityChoice.NewGroup
        return opts to IdentityChoice.NewGroup
    }

    /** 所选身份对应的命令；撞号时核心自动加后缀 */
    fun identityCommands(c: IdentityChoice): List<Step.Command> = when (c) {
        is IdentityChoice.Restore -> listOf(Step.Command("claim_device", JSONObject().put("dev", c.dev).toString()))
        IdentityChoice.NewDevice, IdentityChoice.NewGroup -> listOf(Step.Command("confirm_identity"))
        // 核心的 join_group 自己处理未确认的身份；先 confirm 会建出单人组，加入失败就卡住
        is IdentityChoice.Join -> listOf(
            Step.Command("join_group", JSONObject().put("group", c.group).put("mode", "theirs").toString()),
        )
    }

    /** 身份选项的界面形态 */
    data class IdentityView(
        /** 远端已有本机设备号时「恢复为 …（上次活跃：…）」的文案；空 = 列表形态 */
        val mine: String = "",
        val myId: String = "",
        /** 列表形态：可恢复的设备 (设备号, 文案)、可加入的组 (组号, 「组名 · N 台」) */
        val devices: List<Pair<String, String>> = emptyList(),
        val groups: List<Pair<String, String>> = emptyList(),
        /** 预选项：「本机」形态 0 = 恢复 / 1 = 作为新设备；列表形态 0 = 恢复 / 1 = 加入组 / 2 = 新建组 */
        val defaultMode: Int = 0,
        /** 预选项落在子列表里时的下标 */
        val defaultSub: Int = 0,
    )

    fun identityView(
        opts: List<IdentityChoice>,
        default: IdentityChoice,
        myId: String,
        devs: List<Device>,
        today: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
    ): IdentityView {
        val find = { id: String -> devs.firstOrNull { it.id == id } }
        if (IdentityChoice.NewDevice in opts) {
            val seen = find(myId)?.lastSeen ?: 0
            return IdentityView(
                mine = "恢复为 $myId（上次活跃：${lastSeenText(seen, today, zone)}）",
                myId = myId,
                defaultMode = if (default == IdentityChoice.NewDevice) 1 else 0,
            )
        }
        // 组的台数按名册里全部可读设备算（与设备区一致）：加入后同步的就是这一组
        val groups = groupDevices(devs.filter { it.readable }, "")
        val devItems = mutableListOf<Pair<String, String>>()
        val groupItems = mutableListOf<Pair<String, String>>()
        for (o in opts) {
            when (o) {
                is IdentityChoice.Restore -> find(o.dev)?.let { d ->
                    devItems += o.dev to "${d.title}（${o.dev}） · ${d.detail(today, zone)}"
                }
                is IdentityChoice.Join -> {
                    val g = groups.firstOrNull { it.id == o.group }
                    groupItems += o.group to "${g?.name ?: o.group} · ${g?.devices?.size ?: 0} 台"
                }
                else -> {}
            }
        }
        val (mode, sub) = when (default) {
            is IdentityChoice.Restore -> 0 to devItems.indexOfFirst { it.first == default.dev }.coerceAtLeast(0)
            is IdentityChoice.Join -> 1 to groupItems.indexOfFirst { it.first == default.group }.coerceAtLeast(0)
            else -> 2 to 0
        }
        return IdentityView(myId = myId, devices = devItems, groups = groupItems, defaultMode = mode, defaultSub = sub)
    }

    /** 界面上的选择 → 身份；下标对不上时不猜 */
    fun identityPick(v: IdentityView, mode: Int, dev: Int, group: Int): IdentityChoice? {
        if (v.mine.isNotEmpty()) {
            return when (mode) {
                0 -> IdentityChoice.Restore(v.myId)
                1 -> IdentityChoice.NewDevice
                else -> null
            }
        }
        return when (mode) {
            0 -> v.devices.getOrNull(dev)?.let { IdentityChoice.Restore(it.first) }
            1 -> v.groups.getOrNull(group)?.let { IdentityChoice.Join(it.first) }
            2 -> IdentityChoice.NewGroup
            else -> null
        }
    }

    // ───────────────────────────── 改号与更换组 ─────────────────────────────

    /** 校验并规整设备名：去首尾空白，超长拒绝（不静默截断）。返回 (规整后的值, 错误) */
    fun checkDeviceName(name: String): Pair<String, String?> {
        val n = name.trim()
        return if (n.codePointCount(0, n.length) > DEVICE_NAME_MAX) n to "设备名称不能超过 $DEVICE_NAME_MAX 个字" else n to null
    }

    /** 校验设备号：[a-z0-9-]、1–24 个、不以 - 开头或结尾 */
    fun checkDeviceId(id: String): Pair<String, String?> {
        val s = id.trim()
        val err = when {
            s.isEmpty() || s.length > DEVICE_ID_MAX -> "设备号要 1 到 $DEVICE_ID_MAX 个字符"
            !s.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } -> "设备号只能用小写字母、数字和短横线"
            s.startsWith('-') || s.endsWith('-') -> "设备号不能以短横线开头或结尾"
            else -> null
        }
        return s to err
    }

    /** 改设备号：变了发 `rename_device`，没变为空 */
    fun deviceIdSteps(curId: String, newId: String): Plan {
        val (id, err) = checkDeviceId(newId)
        if (err != null) return Plan.Invalid(err)
        return Plan.Run(if (id == curId) emptyList() else listOf(Step.Command("rename_device", JSONObject().put("id", id).toString())))
    }

    /** 改显示名称：变了写设置，没变为空 */
    fun deviceNameSteps(saved: Form, newName: String): Plan {
        val (name, err) = checkDeviceName(newName)
        if (err != null) return Plan.Invalid(err)
        return Plan.Run(if (name == saved.deviceName.trim()) emptyList() else listOf(Step.SetSettings(saved.copy(deviceName = name).toSettingsJson())))
    }

    /** 同步页里点开对话框改的单个值：标题、输入框标签、对话框里的一句说明、出错时的动作名 */
    enum class EditField(val title: String, val label: String, val hint: String, val action: String) {
        NAME("显示名称", "留空用系统设备名", "其他设备上看到的本机名字", "修改显示名称"),
        DEVICE_ID("设备号", "小写字母、数字、短横线", "区分同一存储里的各台设备；与另一台撞号时给本机换一个", "修改设备号"),
        GROUP_NEW("新建独立组", "组名（可不填）", "本机退出当前组，单独成组", "新建独立组"),
        GROUP_RENAME("重命名本组", "新的组名", "只改组的显示名，组内设备不变", "重命名本组"),
    }

    /** 对话框打开时的初值 */
    fun fieldInitial(f: EditField, device: String, saved: Form, groupName: String): String = when (f) {
        EditField.NAME -> saved.deviceName
        EditField.DEVICE_ID -> device
        EditField.GROUP_NEW -> ""
        EditField.GROUP_RENAME -> groupName
    }

    /** 对话框「确定」要发的步骤；没变为空（直接关框），不合法给原因（显示在框内） */
    fun fieldPlan(f: EditField, input: String, device: String, saved: Form, groupName: String): Plan = when (f) {
        EditField.NAME -> deviceNameSteps(saved, input)
        EditField.DEVICE_ID -> if (device.isEmpty()) Plan.Invalid("还没读到本机设备号，请稍后再试") else deviceIdSteps(device, input)
        EditField.GROUP_NEW -> checkGroupName(input, false).let { (n, e) ->
            if (e != null) Plan.Invalid(e) else Plan.Run(groupChangeCommands(GroupChange.NewGroup(n)))
        }
        EditField.GROUP_RENAME -> checkGroupName(input, true).let { (n, e) ->
            when {
                e != null -> Plan.Invalid(e)
                n == groupName.trim() -> Plan.Run(emptyList())
                else -> Plan.Run(groupChangeCommands(GroupChange.Rename(n)))
            }
        }
    }

    /** 校验组名：去首尾空白，超长拒绝；[required] 时不能为空 */
    fun checkGroupName(name: String, required: Boolean): Pair<String, String?> {
        val n = name.trim()
        val err = when {
            required && n.isEmpty() -> "组名不能为空"
            n.codePointCount(0, n.length) > GROUP_NAME_MAX -> "组名不能超过 $GROUP_NAME_MAX 个字"
            else -> null
        }
        return n to err
    }

    /** 更换组的三种做法 */
    sealed interface GroupChange {
        /** 加入已有组；[theirs] = 用组内设置替换本机，否则用本机替换组内 */
        data class Join(val group: String, val theirs: Boolean) : GroupChange

        /** 退出成新的独立组，组名可空 */
        data class NewGroup(val name: String) : GroupChange
        data class Rename(val name: String) : GroupChange
    }

    fun groupChangeCommands(c: GroupChange): List<Step.Command> = when (c) {
        is GroupChange.Join -> listOf(
            Step.Command("join_group", JSONObject().put("group", c.group).put("mode", if (c.theirs) "theirs" else "mine").toString()),
        )
        is GroupChange.NewGroup -> listOf(
            Step.Command("leave_group", if (c.name.isEmpty()) "{}" else JSONObject().put("name", c.name).toString()),
        )
        is GroupChange.Rename -> listOf(Step.Command("set_group_name", JSONObject().put("name", c.name).toString()))
    }

    /** 加入已有组前的确认文案 */
    fun joinConfirmText(theirs: Boolean): String =
        if (theirs) "本机设置将被组内设置替换（已备份）" else "组内其他设备的设置将被本机替换"

    /** 同步组页顶部的当前组：组名（没有用组号）· N 台；名册没到时只写组名 */
    fun currentGroupLine(group: String, groupName: String, devs: List<Device>): String {
        val name = groupName.ifEmpty { group }
        val n = groupDevices(devs, group).firstOrNull { it.id == group }?.devices?.size ?: 0
        return if (n == 0) name else "$name · $n 台"
    }

    /** 「加入其他组」行的说明 */
    fun joinableSummary(n: Int): String = if (n == 0) "没有可加入的其他组" else "$n 个组可加入"

    /** 「显示名称」行的值：名册里的显示名，还没有时退回设置里的名称 */
    fun displayName(s: Status, saved: Form): String = s.deviceName.trim().ifEmpty { saved.deviceName.trim() }.ifEmpty { "未设置" }

    /** 传给核心的型号：厂商 + 型号；型号已以厂商名开头时不重复（如 Google Pixel 8 而非 Google Google Pixel 8） */
    fun deviceModel(manufacturer: String, model: String): String {
        val m = manufacturer.trim()
        val d = model.trim()
        return if (m.isEmpty() || d.startsWith(m, ignoreCase = true)) d else "$m $d".trim()
    }

    // ───────────────────────────── 配置文本 ─────────────────────────────

    /** 配置文本前缀（核心 `wind_sync::link`）；加口令的在前缀后紧跟 `e1.` */
    private const val LINK_PREFIX = "windinput-sync#"
    private const val LINK_ENCRYPTED = "e1."

    /** 口令最短长度（与核心一致；空 = 不加口令） */
    const val PASSPHRASE_MIN = 8

    /** 去掉空白与零宽字符后的小写形态：与核心的宽松解析一致（聊天软件会插空格、换行） */
    private fun linkCompact(text: String): String =
        text.filterNot { it.isWhitespace() || it == '\u00A0' || it == '\u3000' || it in "\u200B\u200C\u200D\u2060\uFEFF" }
            .lowercase()

    /** 粘贴的文本里是否有配置文本（前缀前面可以有别的文字） */
    fun looksLikeLink(text: String): Boolean = LINK_PREFIX in linkCompact(text)

    /** 配置文本设了口令（提前显示口令框；以 inspect_link 的结论为准） */
    fun linkNeedsPassphrase(text: String): Boolean {
        val c = linkCompact(text)
        val i = c.indexOf(LINK_PREFIX)
        return i >= 0 && c.startsWith(LINK_ENCRYPTED, i + LINK_PREFIX.length)
    }

    /** 口令规则（同核心）：去首尾空白后为空当不加口令，否则至少 [PASSPHRASE_MIN] 个字符。返回错误，null = 可用 */
    fun checkPassphrase(p: String): String? {
        val t = p.trim()
        return if (t.isEmpty() || t.codePointCount(0, t.length) >= PASSPHRASE_MIN) null else "口令至少 $PASSPHRASE_MIN 个字符"
    }

    /** `export_link` 的参数：口令留空不加密（不发该字段）。口令原样，不去空白 */
    fun exportLinkArgs(passphrase: String): String =
        if (passphrase.isBlank()) "{}" else JSONObject().put("passphrase", passphrase).toString()

    /** 导出前的校验与步骤 */
    fun exportLinkSteps(passphrase: String): Plan =
        checkPassphrase(passphrase)?.let { Plan.Invalid(it) }
            ?: Plan.Run(listOf(Step.Command("export_link", exportLinkArgs(passphrase))))

    /** 导出回执：(配置文本, 是否加了口令)；没有文本为 null */
    fun exportReply(json: String): Pair<String, Boolean>? = try {
        val o = JSONObject(json)
        o.optString("link").ifEmpty { null }?.let { it to o.optBoolean("encrypted") }
    } catch (e: JSONException) {
        null
    }

    /** 复制成功的提示，按有没有口令区分 */
    fun exportCopiedText(encrypted: Boolean): String =
        if (encrypted) {
            "已复制配置文本（已加口令），导入时要输入同一个口令；粘贴后请清空剪贴板"
        } else {
            "已复制配置文本（未加口令），粘贴后请清空剪贴板"
        }

    private fun linkArgs(text: String, passphrase: String): String {
        val a = JSONObject().put("link", text).put("reveal", true)
        if (passphrase.isNotEmpty()) a.put("passphrase", passphrase)
        return a.toString()
    }

    /** 解析配置文本：只解析不连接，带 `reveal` 取回存储密码与同步密钥，用来预填向导。口令框没显示时不带口令 */
    fun inspectLinkSteps(text: String, passphrase: String): Plan = when {
        text.isBlank() -> Plan.Invalid("请粘贴配置文本")
        !looksLikeLink(text) -> Plan.Invalid(LINK_ERR_BROKEN)
        else -> Plan.Run(listOf(Step.Command("inspect_link", linkArgs(text, passphrase))))
    }

    /** 导入配置文本后向导的起点：预填的存储表单、存储密码、同步密钥、官方账号 */
    data class LinkStart(val form: Form, val secret: String, val key: String, val expectAccount: String?)

    /** 把解析结果铺到向导第 1 步：表单在 [base]（已保存的设置）上改存储字段，其余（间隔、内容等）原样保留 */
    fun linkStart(p: LinkInspect.Ok, base: Form): LinkStart {
        val f = when (p.kind) {
            BackendKind.OFFICIAL -> base.copy(
                kind = p.kind,
                officialAccountId = p.accountId,
                officialAccount = p.location,
                skipCertVerify = false,
            )
            BackendKind.S3 -> base.copy(
                kind = p.kind,
                s3Endpoint = p.endpoint,
                s3Region = p.region,
                s3Bucket = p.bucket,
                s3Prefix = p.prefix,
                s3AccessKeyId = p.account,
                s3PathStyle = p.pathStyle,
                skipCertVerify = p.skipCertVerify,
            )
            else -> base.copy(kind = p.kind, wdUrl = p.location, wdUser = p.account, skipCertVerify = p.skipCertVerify)
        }
        return LinkStart(
            form = f,
            secret = p.secret,
            key = p.key,
            expectAccount = if (p.kind == BackendKind.OFFICIAL) p.accountId.trim().ifEmpty { null } else null,
        )
    }

    // ───────────────────────────── 耗时步骤的提示 ─────────────────────────────

    const val BUSY_INSPECT = "正在解析配置文本…"
    const val BUSY_CONNECT = "正在连接存储…"
    const val BUSY_JOIN = "正在加入同步库…"
    const val BUSY_CREATE = "正在创建同步库…"
    const val BUSY_RESET = "正在清空远端，可能较慢…"
    const val BUSY_CONTENT = "正在保存同步内容…"
    const val BUSY_IDENTITY = "正在确认本机身份…"

    /** 全部提示，供单测核对长度与非空 */
    val BUSY_NOTES = listOf(BUSY_INSPECT, BUSY_CONNECT, BUSY_JOIN, BUSY_CREATE, BUSY_RESET, BUSY_CONTENT, BUSY_IDENTITY)

    /** inspect_link 的结论 */
    sealed interface LinkInspect {
        /** 解析成功：确认框里显示的存储信息（不含密码与密钥） */
        data class Ok(
            val encrypted: Boolean,
            val kind: BackendKind,
            /** WebDAV 地址；S3 为 endpoint · bucket[/prefix]；官方同步为打码邮箱 */
            val location: String,
            /** WebDAV 用户名或 S3 Access Key ID */
            val account: String,
            val skipCertVerify: Boolean,
            /** 官方同步的账号号（登录时作期望账号），其余为空 */
            val accountId: String = "",
            /** S3 的各字段（[location] 是拼好的显示串） */
            val endpoint: String = "",
            val region: String = "",
            val bucket: String = "",
            val prefix: String = "",
            val pathStyle: Boolean = false,
            /** 存储密码，仅 reveal 解析才有，可为空 */
            val secret: String = "",
            /** 同步密钥，仅 reveal 解析才有 */
            val key: String = "",
        ) : LinkInspect

        /** 要口令（没给或给错了）：显示口令框并提示 */
        data class NeedPassphrase(val message: String) : LinkInspect

        /** 不完整、版本过新等：改了文本才有用 */
        data class Bad(val message: String) : LinkInspect
    }

    fun parseInspect(json: String): LinkInspect = try {
        val o = JSONObject(json)
        val code = o.optString("error_code")
        val err = o.optString("error").ifEmpty { LINK_ERR_BROKEN }
        when {
            code == "need_passphrase" || code == "bad_passphrase" -> LinkInspect.NeedPassphrase(err)
            code.isNotEmpty() -> LinkInspect.Bad(err)
            else -> {
                val b = o.optJSONObject("backend") ?: JSONObject()
                val kind = BackendKind.of(b.optString("type"))
                val s3 = kind == BackendKind.S3
                val official = kind == BackendKind.OFFICIAL
                // 核心会把未知类型报成 too_new；万一没报，同样按版本过新提示
                if (kind == BackendKind.UNKNOWN) LinkInspect.Bad(LINK_ERR_TOO_NEW) else LinkInspect.Ok(
                    encrypted = o.optBoolean("encrypted"),
                    kind = kind,
                    location = if (official) {
                        b.optString("account")
                    } else if (s3) {
                        "${b.optString("endpoint")} · ${b.optString("bucket")}" + b.optString("prefix").let { if (it.isEmpty()) "" else "/$it" }
                    } else {
                        b.optString("url")
                    },
                    account = if (official) "" else if (s3) b.optString("access_key_id") else b.optString("user"),
                    skipCertVerify = o.optBoolean("skip_cert_verify"),
                    accountId = if (official) b.optString("account_id") else "",
                    endpoint = if (s3) b.optString("endpoint") else "",
                    region = if (s3) b.optString("region") else "",
                    bucket = if (s3) b.optString("bucket") else "",
                    prefix = if (s3) b.optString("prefix") else "",
                    pathStyle = s3 && b.optBoolean("path_style"),
                    secret = o.optString("secret"),
                    key = o.optString("key"),
                )
            }
        }
    } catch (e: JSONException) {
        LinkInspect.Bad(LINK_ERR_BROKEN)
    }

    /** 导入前的确认文案；[configured] = 本机已配置同步，要换掉 */
    fun importConfirmText(p: LinkInspect.Ok, configured: Boolean): String {
        val lines = mutableListOf("${p.kind.label}：" + p.location)
        if (p.kind != BackendKind.OFFICIAL) lines += (if (p.kind == BackendKind.S3) "Access Key ID：" else "用户名：") + p.account
        if (p.skipCertVerify && p.kind != BackendKind.OFFICIAL) lines += "跳过证书验证：是"
        lines += ""
        lines += LINK_TRUST_WARN
        if (configured) lines += LINK_REPLACE_WARN
        return lines.joinToString("\n")
    }

    // 核心的错误原文副本（wind_sync_ipc::LINK_ERR_* / LINK_IMPORT_*），整串比对；
    // 由 rust/wind-android/tests/sync_link_consts.rs 对照核心常量钉住
    const val LINK_ERR_BROKEN = "配置文本不完整或已损坏，请重新复制完整内容"
    const val LINK_ERR_NEED_PASSPHRASE = "这段配置文本设了口令，请输入口令"
    const val LINK_ERR_BAD_PASSPHRASE = "口令不对"
    const val LINK_ERR_TOO_NEW = "配置文本来自更新版本的清风输入法，请先升级本机"
    const val IMPORT_UNKNOWN = "导入仍在进行，结果未知，请稍后刷新同步状态"

    /** 导入失败的文案与是否只是提示：结果未知、正忙不算失败；解析类与密钥不对原样；其余带动作名 */
    fun importLinkFailure(e: String): Pair<String, Boolean> = when (val t = e.trim()) {
        IMPORT_UNKNOWN -> IMPORT_UNKNOWN to true
        LINK_ERR_BROKEN, LINK_ERR_NEED_PASSPHRASE, LINK_ERR_BAD_PASSPHRASE, LINK_ERR_TOO_NEW, WRONG_KEY,
        LINK_NEED_LOGIN, LINK_ERR_OTHER_ACCOUNT -> t to false
        // 配置其实已导入，只是读回设置失败：原文显示，不加「导入失败」前缀
        else -> if (t.startsWith(LINK_IMPORT_ADOPT_FAILED)) t to false else failureText("导入配置文本", e)
    }

    /** 导入已成功但读不回设置（wind_sync_ipc::LINK_IMPORT_ADOPT_FAILED），错误为「常量：原因」，按前缀比对 */
    const val LINK_IMPORT_ADOPT_FAILED = "配置已导入，但读取同步设置失败"

    const val LINK_WARN = "配置文本含同步密钥（WebDAV、S3 另含存储密码），只在自己的设备间使用；不设口令时不要发给他人或发到公开场合。"
    const val LINK_PASS_HINT = "导入口令（至少 8 位，留空则不加密）"
    const val LINK_EXPORT_LEAD = "配置文本含存储设置与同步密钥。在其他设备的同步页点「从配置文本导入」，粘贴即可加入。"
    const val LINK_IMPORT_LEAD = "粘贴在另一台设备上复制的配置文本；存储与同步密钥会填好，之后照常一步步确认。"
    const val LINK_IMPORT_INTRO = "粘贴另一台设备复制的配置文本"
    const val LINK_EXPORT_INTRO = "其他设备粘贴后即可加入同步"
    const val LINK_WARN_SHORT = "含同步密钥，只在自己的设备间使用"
    const val LINK_COPY = "复制配置文本"
    const val LINK_TRUST_WARN = "只导入你自己导出的配置文本。导入后本机词库与设置会上传到这个存储。"
    const val LINK_REPLACE_WARN = "将替换当前存储与同步密钥；原存储里的冲突副本与其他设备的统计不会清理。"
}

/**
 * 同步页的子页：[title] 即路由名与标题栏文字，走设置页统一的导航（进出动画、返回保留滚动位置）。
 * [parent] 非空的是二级子页（路由的 detail 层），只从它的上级进入，返回回到上级。
 */
internal enum class SyncFlow(val title: String, val parent: SyncFlow? = null) {
    WIZARD("配置向导"),
    LINK_IMPORT("从配置文本导入"),
    LINK_EXPORT("导出配置文本"),
    IDENTITY("确认本机身份"),
    GROUP("同步组"),
    GROUP_JOIN("加入其他组", GROUP),
    KEY_VIEW("同步密钥"),
    RESET("重置远端"),
    DEVICES("设备列表"),
    PURGE("清除已移除设备的数据", DEVICES),
    USAGE("空间占用"),
    PAIR("设备配对"),
    PAIR_HOST("添加设备", PAIR),
    CLIP_OPTIONS("更多选项"),
    TRANSFER("互传记录");

    companion object {
        fun of(title: String?): SyncFlow? = entries.firstOrNull { it.title == title }

        /** 当前子页：二级子页取 detail，否则取 sub */
        fun current(sub: String?, detail: String?): SyncFlow? = of(detail ?: sub)

        /** 打开 [f] 后的 (sub, detail)：二级子页挂在它的上级之下，一级子页清掉 detail */
        fun openFrom(f: SyncFlow): Pair<String, String?> = f.parent?.let { it.title to f.title } ?: (f.title to null)

        /** 关闭当前子页后的 (sub, detail)：二级回上级，一级回主页面 */
        fun up(sub: String?, detail: String?): Pair<String?, String?> = if (detail != null) sub to null else null to null
    }
}
