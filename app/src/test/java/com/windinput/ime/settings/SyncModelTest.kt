package com.windinput.ime.settings

import com.windinput.ime.settings.SyncModel.BackendKind
import com.windinput.ime.settings.SyncModel.Device
import com.windinput.ime.settings.SyncModel.ErrorKind
import com.windinput.ime.settings.SyncModel.Form
import com.windinput.ime.settings.SyncModel.GroupChange
import com.windinput.ime.settings.SyncModel.IdentityChoice
import com.windinput.ime.settings.SyncModel.Plan
import com.windinput.ime.settings.SyncModel.Step
import com.windinput.ime.settings.SyncModel.WizStep
import java.time.LocalDate
import java.time.ZoneOffset
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncModelTest {

    private val webdav = Form(wdUrl = "https://dav.example.com/w", wdUser = "u", raw = "{}")

    private fun runSteps(p: Plan): List<Step> = (p as Plan.Run).steps

    private fun cmd(s: Step): Step.Command = s as Step.Command

    private fun args(s: Step): JSONObject = JSONObject(cmd(s).args)

    // ── 状态 ──

    @Test
    fun phaseTextMapsKnownAndKeepsUnknown() {
        assertEquals("空闲，已是最新", SyncModel.phaseText("idle"))
        assertEquals("需要生成或粘贴同步密钥", SyncModel.phaseText("needs_setup"))
        assertEquals("状态：x", SyncModel.phaseText("x"))
        assertEquals("状态未知", SyncModel.phaseText(""))
    }

    @Test
    fun errorClassification() {
        assertEquals(ErrorKind.NONE, SyncModel.classifyError("idle", ""))
        assertEquals(ErrorKind.MASS_DELETE, SyncModel.classifyError("halted", "为防误删已暂停：删了 50 个"))
        assertEquals(ErrorKind.NOTICE, SyncModel.classifyError("error", "a.toml 正在被编辑，本轮暂不同步"))
        assertEquals(ErrorKind.DANGER, SyncModel.classifyError("error", "401"))
        assertEquals(ErrorKind.DANGER, SyncModel.classifyError("halted", "别的原因"))
    }

    private val updateRead = "远端同步库已被新版本升级，请把清风输入法更新到最新版本后继续同步"
    private val updateRecvOnly = "只能接收其他设备的改动；把清风输入法更新到最新版本后才能上传本机改动"

    @Test
    fun updateNoticeParsesAndWinsClassification() {
        val s = SyncModel.parseStatus("""{"phase":"error","last_error":"$updateRead","update_notice":"$updateRead"}""")
        assertEquals(updateRead, s.updateNotice)
        assertEquals(ErrorKind.UPDATE, s.errorKind)
        assertEquals("需要更新清风输入法", SyncModel.statusValue(s))
        // 优先于其它归类
        assertEquals(ErrorKind.UPDATE, SyncModel.classifyError("halted", "为防误删已暂停：删了 50 个", updateRead))
        assertEquals(ErrorKind.UPDATE, SyncModel.classifyError("error", "a.toml 正在被编辑，本轮暂不同步", updateRead))
    }

    @Test
    fun updateNoticeShowsWithoutLastError() {
        val s = SyncModel.parseStatus("""{"phase":"idle","last_error":null,"update_notice":"$updateRecvOnly"}""")
        assertEquals("", s.lastError)
        assertEquals(ErrorKind.UPDATE, s.errorKind)
        assertEquals(updateRecvOnly, s.updateNotice)
    }

    @Test
    fun updateNoticeAbsentKeepsOldBehavior() {
        val s = SyncModel.parseStatus("""{"phase":"error","last_error":"401"}""")
        assertEquals("", s.updateNotice)
        assertEquals(ErrorKind.DANGER, s.errorKind)
        assertEquals(ErrorKind.NONE, SyncModel.parseStatus("""{"phase":"idle","update_notice":null}""").errorKind)
        assertEquals("空闲，已是最新", SyncModel.statusValue(SyncModel.parseStatus("""{"phase":"idle"}""")))
    }

    @Test
    fun statusParsesIdentityFieldsAndConfigured() {
        val s = SyncModel.parseStatus(
            """{"installed":true,"enabled":true,"phase":"idle","last_ok":1700000000,"last_error":null,"pending":2,"conflicts":1,
               "has_secret":true,"joined":true,"device":"pixel","group":"g1","group_name":"手机","needs_identity":true}""",
        )
        assertTrue(s.configured && s.hasSecret && s.needsIdentity)
        assertEquals("pixel", s.device)
        assertEquals("手机", s.groupName)
        assertEquals("", s.lastError)
        assertFalse(SyncModel.parseStatus("""{"joined":false}""").configured)
        assertEquals("", SyncModel.parseStatus("不是 JSON").phase)
    }

    @Test
    fun statusValueAndSyncNowRespectIdentityAndDuplicate() {
        val idle = SyncModel.Status(enabled = true, phase = "idle", joined = true)
        assertEquals("空闲，已是最新", SyncModel.statusValue(idle))
        assertTrue(SyncModel.canSyncNow(idle))
        assertEquals("需要确认本机身份", SyncModel.statusValue(idle.copy(needsIdentity = true)))
        assertFalse(SyncModel.canSyncNow(idle.copy(needsIdentity = true)))
        val dup = idle.copy(phase = "error", lastError = "另一台设备在用相同设备号")
        assertTrue(dup.duplicateDevice)
        assertEquals("需要给本机改号", SyncModel.statusValue(dup))
        assertFalse(SyncModel.canSyncNow(dup))
        // 总开关关了不能立即同步
        assertFalse(SyncModel.canSyncNow(idle.copy(enabled = false)))
    }

    @Test
    fun busyFailureIsNoticeOthersCarryLabel() {
        assertEquals("正在同步，请稍后再试" to true, SyncModel.failureText("立即同步", "正在同步，请稍后再试"))
        assertEquals("移除设备失败：网络错误" to false, SyncModel.failureText("移除设备", "网络错误"))
        assertEquals("同步密钥不对", SyncModel.keyErrorText("加入同步库", "同步密钥不对"))
        assertEquals("加入同步库失败：超时", SyncModel.keyErrorText("加入同步库", "超时"))
    }

    // ── 设置 JSON ──

    @Test
    fun settingsRoundTripKeepsUnknownFieldsAndSkipCert() {
        val json = """{"settings":{"enabled":true,"backend":{"type":"webdav","url":"https://x/y","user":"u"},
            "interval_min":30,"device_name":"Pixel","skip_cert_verify":true,"future":1},"has_secret":true}"""
        val f = SyncModel.parseForm(json)
        assertTrue(f.skipCertVerify && f.enabled && !f.s3)
        assertEquals(30, f.intervalMin)
        val out = JSONObject(f.toSettingsJson())
        assertTrue(out.getBoolean("skip_cert_verify"))
        assertEquals(1, out.getInt("future"))
        assertEquals("https://x/y", out.getJSONObject("backend").getString("url"))
        assertEquals(f.copy(raw = out.toString()), SyncModel.parseForm(out.toString()))
        // 关掉时不写该字段（核心默认 false）
        assertFalse(JSONObject(f.copy(skipCertVerify = false).toSettingsJson()).has("skip_cert_verify"))
        // 不得包含任何机密字段
        assertFalse(out.toString().contains("password"))
    }

    @Test
    fun unknownBackendIsReadOnlyAndKeptOnWrite() {
        val json = """{"settings":{"enabled":false,"backend":{"type":"unknown"},"interval_min":20},"has_secret":true}"""
        val f = SyncModel.parseForm(json)
        assertEquals(BackendKind.UNKNOWN, f.kind)
        // 核心以外的写法（不认识的 type）同样算未知，不能落成空白 WebDAV
        assertEquals(BackendKind.UNKNOWN, SyncModel.parseForm("""{"settings":{"backend":{"type":"future"}}}""").kind)
        assertTrue(SyncModel.hasResidue(false, f))
        // 未知类型不发机密
        val steps = SyncModel.wizardTestSteps(f, "pw")
        assertFalse(steps.any { it is Step.Command && it.op == "set_secret" })
        // 核心拒绝只改设置的回绝原文显示
        assertEquals(SyncModel.BACKEND_UNKNOWN to false, SyncModel.failureText("保存同步间隔", SyncModel.BACKEND_UNKNOWN))
        assertFalse(f.backendBlank)
        assertEquals(SyncModel.UNKNOWN_BACKEND_TEXT, SyncModel.storageBrief(f))
        assertEquals(SyncModel.UNKNOWN_BACKEND_TEXT, SyncModel.storageSummary(f))
        // 改别的设置时后端写 unknown（核心会拒绝），不落成 WebDAV
        val b = JSONObject(f.copy(intervalMin = 30).toSettingsJson()).getJSONObject("backend")
        assertEquals("unknown", b.getString("type"))
        assertEquals(1, b.length())
        // 向导默认选官方同步；改选 WebDAV 从空表单开始，算换了位置，要填密码
        val w = SyncModel.wizardForm(f)
        assertEquals(BackendKind.OFFICIAL, w.kind)
        assertTrue(w.backendBlank)
        val filled = w.copy(kind = BackendKind.WEBDAV, wdUrl = "https://dav", wdUser = "u")
        assertTrue(SyncModel.backendLocationChanged(f, filled))
        assertEquals("请填写密码", SyncModel.checkWizardStorage(f, filled, true, ""))
    }

    @Test
    fun unknownBackendOverridesStaleJoinedStatus() {
        val unknown = SyncModel.parseForm("""{"settings":{"backend":{"type":"unknown"}}}""")
        // 降级后快照里还留着 joined=true：仍走只读态
        assertEquals(SyncModel.PageMode.UNKNOWN_BACKEND, SyncModel.pageMode(configured = true, saved = unknown))
        assertEquals(SyncModel.PageMode.UNKNOWN_BACKEND, SyncModel.pageMode(configured = false, saved = unknown))
        assertEquals(SyncModel.PageMode.CONFIGURED, SyncModel.pageMode(true, webdav))
        assertEquals(SyncModel.PageMode.SETUP, SyncModel.pageMode(false, webdav))
    }

    @Test
    fun backendKindFromType() {
        assertEquals(BackendKind.WEBDAV, BackendKind.of("webdav"))
        assertEquals(BackendKind.S3, BackendKind.of("s3"))
        assertEquals(BackendKind.UNKNOWN, BackendKind.of("unknown"))
        assertEquals(listOf(BackendKind.OFFICIAL, BackendKind.WEBDAV, BackendKind.S3), BackendKind.selectable)
    }

    @Test
    fun settingsDefaultsAndDropsLegacyScope() {
        val f = SyncModel.parseForm("""{"settings":{"enabled":false,"scope":{"config":true}}}""")
        assertEquals(15, f.intervalMin)
        assertFalse(f.skipCertVerify)
        val out = JSONObject(f.toSettingsJson())
        assertFalse(out.has("scope"))
        // 没启用且后端全空：不写后端
        assertFalse(out.has("backend"))
    }

    @Test
    fun s3BackendParsesAndWrites() {
        val json = """{"settings":{"enabled":true,"backend":{"type":"s3","endpoint":"https://h","bucket":"b","access_key_id":"k","path_style":true,"region":"","prefix":"p"}}}"""
        val f = SyncModel.parseForm(json)
        assertTrue(f.s3 && f.s3PathStyle && !f.backendBlank)
        val b = JSONObject(f.toSettingsJson()).getJSONObject("backend")
        assertEquals("s3", b.getString("type"))
        assertEquals("p", b.getString("prefix"))
        assertTrue(b.getBoolean("path_style"))
    }

    @Test
    fun storageSummaryMarksSkipCert() {
        assertEquals("WebDAV · https://dav.example.com/w*** · 用户 u***", SyncModel.storageSummary(webdav))
        assertEquals(
            "WebDAV · https://dav.example.com/w*** · 用户 u*** · 跳过证书验证",
            SyncModel.storageSummary(webdav.copy(skipCertVerify = true)),
        )
        assertEquals("未设置", SyncModel.storageSummary(Form(skipCertVerify = true)))
    }

    @Test
    fun intervalClampsTo1Through1440() {
        assertEquals(1, SyncModel.clampInterval(0.0))
        assertEquals(1440, SyncModel.clampInterval(99999.0))
        assertEquals(15, SyncModel.clampInterval(Double.NaN))
        assertEquals(15, SyncModel.clampInterval("abc"))
        assertEquals(30, SyncModel.clampInterval(" 30 "))
        assertNull(SyncModel.intervalChange(webdav, 15.0))
        assertEquals(60, SyncModel.intervalChange(webdav, 60.0)?.intervalMin)
    }

    @Test
    fun secretArgsAndPlaceholderNeverCarryContent() {
        assertNull(SyncModel.secretArgs(""))
        assertEquals("pw", JSONObject(SyncModel.secretArgs("pw")!!).getString("password"))
        assertEquals("已保存，留空则不修改", SyncModel.secretPlaceholder(true, true))
        assertEquals("如已保存过密码可留空", SyncModel.secretPlaceholder(false, true))
        assertEquals("未设置", SyncModel.secretPlaceholder(false, false))
    }

    // ── 存储位置 ──

    @Test
    fun storageBriefShowsTypeHostAndBucket() {
        assertEquals("WebDAV · dav.example.com", SyncModel.storageBrief(webdav))
        assertEquals("WebDAV · h:8080", SyncModel.storageBrief(Form(wdUrl = "https://me@h:8080/dav/?x", wdUser = "u")))
        assertEquals("S3 · s3.example.com · b***", SyncModel.storageBrief(Form(kind = BackendKind.S3, s3Endpoint = "https://s3.example.com/", s3Bucket = " b ")))
        assertEquals("未设置", SyncModel.storageBrief(Form()))
    }

    @Test
    fun trailingSlashIsSameLocation() {
        assertFalse(SyncModel.backendLocationChanged(webdav, webdav.copy(wdUrl = "https://dav.example.com/w/")))
        val s3 = Form(kind = BackendKind.S3, s3Endpoint = "https://h:9000", s3Bucket = "b", s3AccessKeyId = "k")
        assertFalse(SyncModel.backendLocationChanged(s3, s3.copy(s3Endpoint = "https://h:9000//")))
        assertTrue(SyncModel.backendLocationChanged(s3, s3.copy(s3Bucket = "c")))
        assertTrue(SyncModel.backendLocationChanged(s3, s3.copy(s3AccessKeyId = "k2")))
        // 与核心指纹一致：区域、前缀、寻址方式不算换位置
        assertFalse(SyncModel.backendLocationChanged(s3, s3.copy(s3Region = "auto", s3Prefix = "p", s3PathStyle = true)))
        assertTrue(SyncModel.backendLocationChanged(webdav, webdav.copy(wdUser = "v")))
        // 切换后端类型也算换位置
        assertTrue(SyncModel.backendLocationChanged(webdav, webdav.copy(kind = BackendKind.S3, s3Endpoint = "https://s3")))
    }

    @Test
    fun relocatedHintOnlyWhenMovedWithoutSecret() {
        val moved = webdav.copy(wdUrl = "https://other.example.com/w")
        assertTrue(SyncModel.relocatedWithoutSecret(webdav, moved, ""))
        assertFalse(SyncModel.relocatedWithoutSecret(webdav, moved, "pw"))
        // 只切换证书校验、首次配置都不算
        assertFalse(SyncModel.relocatedWithoutSecret(webdav, webdav.copy(skipCertVerify = true), ""))
        assertFalse(SyncModel.relocatedWithoutSecret(Form(), webdav, ""))
        assertEquals("请填写密码", SyncModel.checkWizardStorage(webdav, moved, true, ""))
    }

    @Test
    fun connectionTextFollowsTestReply() {
        assertEquals("连接成功，本机已加入", SyncModel.connectionText("""{"remote_initialized":true,"joined":true}"""))
        assertEquals("连接成功，存储里还没有同步库，下一步生成同步密钥", SyncModel.connectionText("""{"remote_initialized":false}"""))
    }

    // ── 清除配置与重置远端 ──

    @Test
    fun clearConfigSendsConfirm() {
        val steps = SyncModel.clearConfigSteps()
        assertEquals(1, steps.size)
        assertEquals("clear_config", cmd(steps[0]).op)
        assertTrue(args(steps[0]).getBoolean("confirm"))
        // 正在清除时其他命令被拒：只是提示
        assertEquals("正在清除同步配置，请稍后" to true, SyncModel.failureText("立即同步", "正在清除同步配置，请稍后"))
    }

    @Test
    fun clearUnknownIsNoticeOthersCarryLabel() {
        assertEquals(SyncModel.CLEAR_UNKNOWN to true, SyncModel.clearFailure(" 清除仍在进行，结果未知，请稍后刷新同步状态 "))
        assertEquals("正在同步，请稍后再试" to true, SyncModel.clearFailure("正在同步，请稍后再试"))
        assertEquals("清除同步配置失败：删不掉" to false, SyncModel.clearFailure("删不掉"))
    }

    @Test
    fun residueIsSecretOrSavedBackendNotDeviceId() {
        assertFalse(SyncModel.hasResidue(false, Form()))
        assertTrue(SyncModel.hasResidue(true, Form()))
        assertTrue(SyncModel.hasResidue(false, webdav))
        assertEquals("WebDAV · dav.example.com · 未加入同步", SyncModel.residueText(webdav))
        assertEquals("本机留有部分同步配置，可重新配置或清除", SyncModel.residueText(Form()))
    }

    @Test
    fun resetNeedsTypedWord() {
        assertTrue(SyncModel.resetWordOk(" 重置远端 "))
        assertFalse(SyncModel.resetWordOk("重置"))
        assertFalse(SyncModel.resetWordOk(""))
    }

    @Test
    fun maskedKeyHidesLengthAndGroups() {
        val masked = SyncModel.maskKey("a-b-c-d-e-f-g-h-i")
        assertEquals(masked, SyncModel.maskKey("abcd-efgh"))
        assertFalse('-' in masked)
        assertFalse('\n' in masked)
    }

    // ── 子页路由 ──

    @Test
    fun flowRoutes() {
        assertEquals(SyncFlow.LINK_IMPORT.title to null, SyncFlow.openFrom(SyncFlow.LINK_IMPORT))
        // 二级子页挂在上级下面，返回回到上级；当前页取最深一层
        assertEquals(SyncFlow.PAIR.title to SyncFlow.PAIR_HOST.title, SyncFlow.openFrom(SyncFlow.PAIR_HOST))
        assertEquals(SyncFlow.PAIR_HOST, SyncFlow.current(SyncFlow.PAIR.title, SyncFlow.PAIR_HOST.title))
        assertEquals(SyncFlow.PAIR, SyncFlow.current(SyncFlow.PAIR.title, null))
        assertEquals(SyncFlow.PAIR.title to null, SyncFlow.up(SyncFlow.PAIR.title, SyncFlow.PAIR_HOST.title))
        assertEquals(null to null, SyncFlow.up(SyncFlow.PAIR.title, null))
        // 上级只有一层：二级子页的上级本身是一级子页
        for (f in SyncFlow.entries) assertNull("$f", f.parent?.parent)
        assertEquals(SyncFlow.LINK_EXPORT, SyncFlow.current(null, SyncFlow.LINK_EXPORT.title))
        assertNull(SyncFlow.current(null, null))
        assertNull(SyncFlow.current("别的页", null))
        assertEquals(null to null, SyncFlow.up(SyncFlow.WIZARD.title, null))
        assertEquals(SyncFlow.RESET.title to null, SyncFlow.up(SyncFlow.RESET.title, SyncFlow.LINK_IMPORT.title))
    }

    @Test
    fun serverCardTitleAndSubtitle() {
        assertEquals("已配置 · WebDAV", SyncModel.serverTitle(webdav))
        assertEquals("https://dav.example.com/w*** · 用户 u***", SyncModel.serverSubtitle(webdav))
        assertEquals("https://dav.example.com/w*** · 用户 u*** · 跳过证书验证", SyncModel.serverSubtitle(webdav.copy(skipCertVerify = true)))
        val s3 = Form(kind = BackendKind.S3, s3Endpoint = "https://s3.example.com", s3Bucket = "b", s3Prefix = "p")
        assertEquals("已配置 · S3", SyncModel.serverTitle(s3))
        assertEquals("https://s3.example.com · b***/p***", SyncModel.serverSubtitle(s3))
        assertEquals("https://s3.example.com · b*** · 跳过证书验证", SyncModel.serverSubtitle(s3.copy(s3Prefix = "", skipCertVerify = true)))
        val o = Form(kind = BackendKind.OFFICIAL, officialAccountId = "u1", officialAccount = "a***@example.com", skipCertVerify = true)
        assertEquals("已配置 · 官方同步", SyncModel.serverTitle(o))
        assertEquals("账号 a***@example.com", SyncModel.serverSubtitle(o))
        assertEquals("", SyncModel.serverSubtitle(o.copy(officialAccount = "")))
    }

    @Test
    fun flowTitlesAreDistinct() {
        assertEquals(SyncFlow.entries.size, SyncFlow.entries.map { it.title }.toSet().size)
    }

    // ── 同步密钥 ──

    @Test
    fun keyStepsAndReplies() {
        assertEquals(listOf(Step.Command("create_key")), SyncModel.createKeySteps())
        assertEquals(Plan.Invalid("请粘贴同步密钥"), SyncModel.importKeySteps("  "))
        val steps = runSteps(SyncModel.importKeySteps("abcd-efgh"))
        assertEquals("import_key", cmd(steps[0]).op)
        assertEquals("abcd-efgh", args(steps[0]).getString("key"))
        assertEquals(Step.ReadStatus, steps[1])
        assertEquals("k", SyncModel.keyFromReply("""{"ok":true,"key":"k"}"""))
        assertNull(SyncModel.keyFromReply("""{"key":""}"""))
        assertEquals("a-b-c-d-e-f-g\nh-i", SyncModel.keyLines("a-b-c-d-e-f-g-h-i"))
        assertEquals("a-b", SyncModel.keyLines("a-b"))
    }

    // ── 向导 ──

    @Test
    fun wizardStepFlow() {
        assertEquals(WizStep.TEST, SyncModel.nextStep(WizStep.STORAGE, false, "", false))
        assertEquals(WizStep.KEY, SyncModel.nextStep(WizStep.TEST, false, "", false))
        // 已加入、或远端还没有库：先选内容；选完去哪由界面状态记着
        assertEquals(WizStep.CONTENT, SyncModel.nextStep(WizStep.TEST, true, "", true))
        assertEquals(WizStep.CONTENT, SyncModel.nextStep(WizStep.TEST, false, "empty", false))
        assertEquals(WizStep.IDENTITY, SyncModel.nextStep(WizStep.CONTENT, true, "", true))
        assertEquals(WizStep.DONE, SyncModel.nextStep(WizStep.CONTENT, true, "", false))
        // 首台设备生成同步密钥后跳过身份步骤；粘贴加入后先选内容再选身份
        assertEquals(WizStep.DONE, SyncModel.nextStep(WizStep.KEY, false, "init", false))
        assertEquals(WizStep.CONTENT, SyncModel.nextStep(WizStep.KEY, false, "import", false))
        assertNull(SyncModel.backStep(WizStep.CONTENT))
        assertEquals(WizStep.STORAGE, SyncModel.backStep(WizStep.KEY))
        assertNull(SyncModel.backStep(WizStep.IDENTITY))
    }

    @Test
    fun wizardStorageCheck() {
        assertEquals("请填写存储地址", SyncModel.checkWizardStorage(Form(), Form(), false, ""))
        assertEquals("请填写密码", SyncModel.checkWizardStorage(Form(), webdav, false, ""))
        assertEquals("请填写 Secret", SyncModel.checkWizardStorage(Form(), Form(kind = BackendKind.S3, s3Endpoint = "https://s3"), false, ""))
        // 已有存储参数、位置没变：可留空用已存密码
        assertNull(SyncModel.checkWizardStorage(webdav, webdav, false, ""))
        assertNull(SyncModel.checkWizardStorage(Form(), webdav, false, "pw"))
    }

    @Test
    fun wizardTestStepsEnableAndEndWithStatus() {
        val steps = SyncModel.wizardTestSteps(webdav, "pw")
        assertTrue(JSONObject((steps[0] as Step.SetSettings).json).getBoolean("enabled"))
        assertEquals(listOf("set_secret", "test_connection"), steps.subList(1, 3).map { cmd(it).op })
        assertEquals(Step.ReadStatus, steps.last())
        assertEquals(3, SyncModel.wizardTestSteps(webdav, "").size)
        assertTrue(SyncModel.canRetryTest(null, 0))
        assertFalse(SyncModel.canRetryTest(1, 1))
        assertTrue(SyncModel.canRetryTest(1, 2))
    }

    // ── 设备与身份 ──

    private val devs = listOf(
        Device("pc", "台式机", "windows", lastSeen = 300, group = "pc"),
        Device("pixel", "Pixel", "android", lastSeen = 200, group = "phones", groupName = "手机"),
        Device("mi", "小米", "android", lastSeen = 100, group = "phones"),
        Device("ipad", "iPad", "ios", lastSeen = 400, group = "ipad"),
        Device("bad", readable = false, lastSeen = 500),
    )

    @Test
    fun currentGroupAndJoinable() {
        assertEquals("手机 · 2 台", SyncModel.currentGroupLine("phones", "手机", devs))
        assertEquals("phones", SyncModel.currentGroupLine("phones", "", emptyList()))
        assertEquals("没有可加入的其他组", SyncModel.joinableSummary(0))
        assertEquals("2 个组可加入", SyncModel.joinableSummary(2))
    }

    @Test
    fun identityOptionsOnlyListAndroidDevicesAndGroups() {
        val (opts, default) = SyncModel.identityOptions("newphone", devs)
        assertEquals(
            listOf(IdentityChoice.Restore("pixel"), IdentityChoice.Restore("mi"), IdentityChoice.Join("phones"), IdentityChoice.NewGroup),
            opts,
        )
        assertEquals(IdentityChoice.NewGroup, default)
    }

    @Test
    fun identityOptionsForReinstalledDeviceDefaultToRestore() {
        val (opts, default) = SyncModel.identityOptions("pixel", devs, SyncModel.SAME_ID_RESTORE)
        assertEquals(listOf(IdentityChoice.Restore("pixel"), IdentityChoice.NewDevice), opts)
        assertEquals(IdentityChoice.Restore("pixel"), default)
    }

    @Test
    fun sameModelPhoneDefaultsToNewDeviceButStillOffersRestore() {
        val st = SyncModel.parseStatus("""{"device":"pixel","same_id_default":"new_device"}""")
        assertEquals(SyncModel.SAME_ID_NEW_DEVICE, st.sameIdDefault)
        val (opts, default) = SyncModel.identityOptions("pixel", devs, st.sameIdDefault)
        assertEquals(listOf(IdentityChoice.Restore("pixel"), IdentityChoice.NewDevice), opts)
        assertEquals(IdentityChoice.NewDevice, default)
        // 直接确定 = confirm_identity，核心给本机分 <号>-2
        assertEquals(listOf(Step.Command("confirm_identity")), SyncModel.identityCommands(default))
        val v = SyncModel.identityView(opts, default, "pixel", devs, LocalDate.of(2026, 1, 2), ZoneOffset.UTC)
        assertEquals(1, v.defaultMode)
        assertTrue(v.mine.startsWith("恢复为 pixel"))
    }

    @Test
    fun sameIdDefaultRestoreOnlyWhenCoreSaysSo() {
        // 缺省按作为新设备：宁可多出一台，不顶替别人
        assertEquals(SyncModel.SAME_ID_NEW_DEVICE, SyncModel.parseStatus("""{"device":"pixel"}""").sameIdDefault)
        assertEquals(IdentityChoice.NewDevice, SyncModel.identityOptions("pixel", devs).second)
        val (_, d) = SyncModel.identityOptions("pixel", devs, SyncModel.SAME_ID_RESTORE)
        assertEquals(IdentityChoice.Restore("pixel"), d)
    }

    @Test
    fun importBusyIsNoticeForAnyCommand() {
        assertEquals("正在导入配置文本，请稍后" to true, SyncModel.failureText("保存同步间隔", "正在导入配置文本，请稍后"))
        assertEquals("正在导入配置文本，请稍后" to true, SyncModel.importLinkFailure("正在导入配置文本，请稍后"))
        assertEquals(SyncModel.IMPORT_UNKNOWN, "导入仍在进行，结果未知，请稍后刷新同步状态")
    }

    @Test
    fun tooNewEncryptedShowsOnlyUpgradeHint() {
        val v = SyncModel.parseInspect("""{"encrypted":true,"error_code":"too_new","error":"配置文本来自更新版本的清风输入法，请先升级本机"}""")
        assertEquals(SyncModel.LinkInspect.Bad(SyncModel.LINK_ERR_TOO_NEW), v)
        assertFalse("口令" in (v as SyncModel.LinkInspect.Bad).message)
    }

    @Test
    fun invalidSettingsInspectStaysOnFormWithReason() {
        val v = SyncModel.parseInspect(
            """{"encrypted":false,"error_code":"invalid_settings","error":"WebDAV 明文 http 只允许内网地址","backend":{"type":"webdav","url":"http://***@1.2.3.4/","user":"u"}}""",
        )
        assertEquals(SyncModel.LinkInspect.Bad("WebDAV 明文 http 只允许内网地址"), v)
    }

    @Test
    fun selfComesFromIsSelfNotFromId() {
        // 未确认身份时同号条目 is_self=false：不算本机，但核心标为不可移除
        val d = SyncModel.parseDevices("""{"devices":[{"id":"pixel","name":"A","is_self":false,"removable":false}]}""").single()
        assertFalse(d.isSelf)
        assertFalse(d.removable)
        // 缺 removable 按不可移除
        val old = SyncModel.parseDevices("""{"devices":[{"id":"a","is_self":true},{"id":"b"},{"id":"c","removable":true}]}""")
        assertEquals(listOf(false, false, true), old.sortedBy { it.id }.map { it.removable })
    }

    @Test
    fun identityChoiceMapsToCommands() {
        val claim = SyncModel.identityCommands(IdentityChoice.Restore("pixel")).single()
        assertEquals("claim_device", claim.op)
        assertEquals("pixel", args(claim).getString("dev"))
        val join = SyncModel.identityCommands(IdentityChoice.Join("phones")).single()
        assertEquals("join_group", join.op)
        assertEquals("theirs", args(join).getString("mode"))
        assertEquals(listOf(Step.Command("confirm_identity")), SyncModel.identityCommands(IdentityChoice.NewGroup))
        assertEquals(listOf(Step.Command("confirm_identity")), SyncModel.identityCommands(IdentityChoice.NewDevice))
    }

    @Test
    fun identityViewAndPick() {
        val today = LocalDate.of(2026, 1, 2)
        val (opts, default) = SyncModel.identityOptions("newphone", devs)
        val v = SyncModel.identityView(opts, default, "newphone", devs, today, ZoneOffset.UTC)
        assertEquals(listOf("pixel", "mi"), v.devices.map { it.first })
        assertEquals("手机 · 2 台", v.groups.single().second)
        assertEquals(2, v.defaultMode)
        assertEquals(IdentityChoice.Restore("mi"), SyncModel.identityPick(v, 0, 1, 0))
        assertEquals(IdentityChoice.Join("phones"), SyncModel.identityPick(v, 1, 0, 0))
        assertEquals(IdentityChoice.NewGroup, SyncModel.identityPick(v, 2, 0, 0))
        assertNull(SyncModel.identityPick(v, 0, 9, 0))
        val mine = SyncModel.identityOptions("pixel", devs).let { (o, d) -> SyncModel.identityView(o, d, "pixel", devs, today, ZoneOffset.UTC) }
        assertTrue(mine.mine.startsWith("恢复为 pixel"))
        assertEquals(IdentityChoice.NewDevice, SyncModel.identityPick(mine, 1, 0, 0))
    }

    @Test
    fun groupDevicesPutsMineFirstAndNamesGroups() {
        val groups = SyncModel.groupDevices(devs, "phones")
        assertEquals("phones", groups.first().id)
        assertEquals("手机", groups.first().name)
        assertEquals(listOf("pixel", "mi"), groups.first().devices.map { it.id })
        assertEquals("手机 · 2 台设备", SyncModel.groupLine("phones", "手机", devs))
        assertEquals("g", SyncModel.groupLine("g", "", emptyList()))
    }

    @Test
    fun joinableGroupsOnlyAndroidAndNotMine() {
        val more = devs + Device("tab", "平板", "android", lastSeen = 50, group = "tabs")
        assertEquals(listOf("phones"), SyncModel.joinableGroups("tabs", more).map { it.id })
        assertEquals(listOf("tabs"), SyncModel.joinableGroups("phones", more).map { it.id })
    }

    @Test
    fun groupChangeCommands() {
        val join = SyncModel.groupChangeCommands(GroupChange.Join("phones", theirs = false)).single()
        assertEquals("join_group", join.op)
        assertEquals("mine", args(join).getString("mode"))
        assertEquals(listOf(Step.Command("leave_group", "{}")), SyncModel.groupChangeCommands(GroupChange.NewGroup("")))
        assertEquals("新组", args(SyncModel.groupChangeCommands(GroupChange.NewGroup("新组")).single()).getString("name"))
        val rename = SyncModel.groupChangeCommands(GroupChange.Rename("家里")).single()
        assertEquals("set_group_name", rename.op)
        assertEquals("家里", args(rename).getString("name"))
    }

    @Test
    fun deviceIdAndNameStepsOnlySendChanges() {
        val saved = webdav.copy(deviceName = "Pixel")
        assertEquals(Plan.Invalid("设备号只能用小写字母、数字和短横线"), SyncModel.deviceIdSteps("pixel", "Pixel"))
        assertEquals(Plan.Invalid("设备号不能以短横线开头或结尾"), SyncModel.deviceIdSteps("pixel", "-p"))
        assertEquals(Plan.Run(emptyList()), SyncModel.deviceIdSteps("pixel", " pixel "))
        val id = runSteps(SyncModel.deviceIdSteps("pixel", "pixel-2")).single()
        assertEquals("rename_device", cmd(id).op)
        assertEquals("pixel-2", args(id).getString("id"))
        assertEquals(Plan.Run(emptyList()), SyncModel.deviceNameSteps(saved, " Pixel "))
        val name = runSteps(SyncModel.deviceNameSteps(saved, "新名")).single()
        assertEquals("新名", JSONObject((name as Step.SetSettings).json).getString("device_name"))
        assertTrue(SyncModel.deviceNameSteps(saved, "长".repeat(SyncModel.DEVICE_NAME_MAX + 1)) is Plan.Invalid)
    }

    /** 四种对话框：初值、没变直接关、不合法给原因、合法给对应命令 */
    @Test
    fun fieldDialogPlans() {
        val saved = webdav.copy(deviceName = "Pixel")
        assertEquals("Pixel", SyncModel.fieldInitial(SyncModel.EditField.NAME, "pixel", saved, "家里"))
        assertEquals("pixel", SyncModel.fieldInitial(SyncModel.EditField.DEVICE_ID, "pixel", saved, "家里"))
        assertEquals("", SyncModel.fieldInitial(SyncModel.EditField.GROUP_NEW, "pixel", saved, "家里"))
        assertEquals("家里", SyncModel.fieldInitial(SyncModel.EditField.GROUP_RENAME, "pixel", saved, "家里"))

        // 还没读到本机设备号时不发改号
        assertTrue(SyncModel.fieldPlan(SyncModel.EditField.DEVICE_ID, "pixel-2", "", saved, "") is Plan.Invalid)
        assertEquals("rename_device", cmd(runSteps(SyncModel.fieldPlan(SyncModel.EditField.DEVICE_ID, "pixel-2", "pixel", saved, "")).single()).op)
        assertEquals(Plan.Run(emptyList()), SyncModel.fieldPlan(SyncModel.EditField.NAME, "Pixel", "pixel", saved, ""))

        // 新建组：组名可空
        val leave = runSteps(SyncModel.fieldPlan(SyncModel.EditField.GROUP_NEW, " ", "pixel", saved, "家里")).single()
        assertEquals("leave_group", cmd(leave).op)
        assertEquals("{}", cmd(leave).args)
        assertEquals("办公室", args(runSteps(SyncModel.fieldPlan(SyncModel.EditField.GROUP_NEW, "办公室", "pixel", saved, "")).single()).getString("name"))

        // 重命名：不能为空，与现名相同不发
        assertEquals(Plan.Invalid("组名不能为空"), SyncModel.fieldPlan(SyncModel.EditField.GROUP_RENAME, "  ", "pixel", saved, "家里"))
        assertEquals(Plan.Run(emptyList()), SyncModel.fieldPlan(SyncModel.EditField.GROUP_RENAME, " 家里 ", "pixel", saved, "家里"))
        assertEquals("set_group_name", cmd(runSteps(SyncModel.fieldPlan(SyncModel.EditField.GROUP_RENAME, "公司", "pixel", saved, "家里")).single()).op)
    }

    /** 对话框里的说明一行写得下 */
    @Test
    fun fieldHintsAreShort() {
        for (f in SyncModel.EditField.entries) assertTrue("$f", f.hint.length <= 28)
    }

    @Test
    fun resetReadyNeedsWordKeyAndIdle() {
        assertFalse(SyncModel.resetReady("", "", false))
        assertTrue(SyncModel.resetReady(" 重置远端 ", "", false))
        assertFalse("忙时不可点", SyncModel.resetReady("重置远端", "", true))
        assertFalse("指定的密钥不合法", SyncModel.resetReady("重置远端", "abc", false))
        assertTrue(SyncModel.resetReady("重置远端", "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567ABCDEFGHIJKLMNOPQRST", false))
    }

    @Test
    fun usageValuePlacement() {
        assertTrue(SyncModel.usageValueInline("12.5 MB"))
        assertTrue(SyncModel.usageValueInline(SyncModel.UNREFERENCED_UNKNOWN))
        assertFalse(SyncModel.usageValueInline("学习数据 1.0 KB · 打字统计 2.0 KB"))
        assertEquals("将清除 2 台设备留在存储里的数据，无法恢复。", SyncModel.purgeConfirmText(2))
    }

    @Test
    fun groupNameChecks() {
        assertEquals("组名不能为空", SyncModel.checkGroupName(" ", required = true).second)
        assertNull(SyncModel.checkGroupName(" ", required = false).second)
        assertEquals("组名不能超过 64 个字", SyncModel.checkGroupName("字".repeat(65), false).second)
    }

    @Test
    fun deviceDetailAndLastSeen() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 1, 2)
        val noon = today.atTime(12, 30).toEpochSecond(zone)
        assertEquals("今天 12:30", SyncModel.lastSeenText(noon, today, zone))
        assertEquals("昨天 12:30", SyncModel.lastSeenText(noon - 86400, today, zone))
        assertEquals("最后在线未知", SyncModel.lastSeenText(0, today, zone))
        assertEquals("Android · v1.2 · 今天 12:30", Device("p", "P", "android", appVersion = "v1.2", lastSeen = noon).detail(today, zone))
        assertEquals("未知设备（无法解密）", Device("x", readable = false).title)
    }

    @Test
    fun outdatedDeviceDetailAndParse() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 1, 2)
        val noon = today.atTime(12, 30).toEpochSecond(zone)
        assertEquals(
            "Windows · v0.1 · 需要更新 · 今天 12:30",
            Device("w", "W", "windows", appVersion = "0.1", lastSeen = noon, outdated = true).detail(today, zone),
        )
        // 不可读设备不加「需要更新」
        assertEquals("最后在线未知", Device("x", readable = false, outdated = true).detail(today, zone))
        val list = SyncModel.parseDevices("""{"devices":[{"id":"a","level":1,"outdated":true},{"id":"b","level":2}]}""")
        assertTrue(list.single { it.id == "a" }.outdated)
        assertFalse(list.single { it.id == "b" }.outdated)
    }

    @Test
    fun parseDevicesSortsSelfFirst() {
        val list = SyncModel.parseDevices(
            """{"devices":[{"id":"a","last_seen":5},{"id":"me","is_self":true,"last_seen":1,"group":"g","group_name":"组"},{"id":"","last_seen":9}]}""",
        )
        assertEquals(listOf("me", "a"), list.map { it.id })
        assertEquals("组", list.first().groupName)
    }

    @Test
    fun keyboardSyncIntervalFollowsSettings() {
        assertEquals(15uL * 60uL, SyncModel.intervalSecs("""{"settings":{"enabled":true}}"""))
        assertEquals(30uL * 60uL, SyncModel.intervalSecs("""{"settings":{"interval_min":30}}"""))
        assertEquals(1440uL * 60uL, SyncModel.intervalSecs("""{"settings":{"interval_min":99999}}"""))
        assertEquals(60uL, SyncModel.intervalSecs("""{"settings":{"interval_min":0}}"""))
        assertEquals(15uL * 60uL, SyncModel.intervalSecs("不是 JSON"))
    }

    // ── 同步内容、已移除设备、空间占用 ──

    private val usageJson = """
        {"installed":true,"joined":true,
         "removed_with_data":["old1","old2"],
         "usage":{"computed_at":1000,"total":1536,"blobs":2048,"blobs_unreferenced":512,
           "devices":[{"id":"d1","learned":1024,"stats":10},{"id":"gone","learned":0,"stats":2048}],
           "other":100,
           "provider":{"used":3145728,"available":1073741824}},
         "usage_busy":true,"usage_error":"超时"}
    """.trimIndent()

    @Test
    fun statusParsesRemovedAndUsage() {
        val s = SyncModel.parseStatus(usageJson)
        assertEquals(listOf("old1", "old2"), s.removedWithData)
        assertTrue(s.usageBusy)
        assertEquals("超时", s.usageError)
        val u = s.usage!!
        assertEquals(1536L, u.total)
        assertEquals(512L, u.blobsUnreferenced)
        assertEquals(listOf("d1", "gone"), u.devices.map { it.id })
        assertEquals(1073741824L, u.provider!!.available)
        assertNull(u.provider.quota)
    }

    @Test
    fun statusWithoutNewFieldsIsEmpty() {
        val s = SyncModel.parseStatus("""{"joined":true}""")
        assertTrue(s.removedWithData.isEmpty())
        assertNull(s.usage)
        assertFalse(s.usageBusy)
        assertNull(s.usageError)
    }

    @Test
    fun usageSizeUnits() {
        assertEquals("0 B", SyncModel.usageSize(0))
        assertEquals("1023 B", SyncModel.usageSize(1023))
        assertEquals("1.0 KB", SyncModel.usageSize(1024))
        assertEquals("1.5 KB", SyncModel.usageSize(1536))
        assertEquals("3.0 MB", SyncModel.usageSize(3L * 1024 * 1024))
        assertEquals("2.0 GB", SyncModel.usageSize(2L * 1024 * 1024 * 1024))
        assertEquals("2048.0 GB", SyncModel.usageSize(2048L * 1024 * 1024 * 1024))
    }

    @Test
    fun usageLineRules() {
        val base = SyncModel.parseStatus(usageJson)
        assertEquals("统计中…", SyncModel.usageLine(base))
        val idle = base.copy(usageBusy = false)
        assertEquals("已用 1.5 KB · 网盘剩余 1.0 GB", SyncModel.usageLine(idle))
        assertEquals("未统计", SyncModel.usageLine(idle.copy(usage = null)))
        // 没有剩余：只给已用
        val noFree = idle.copy(usage = idle.usage!!.copy(provider = null))
        assertEquals("已用 1.5 KB", SyncModel.usageLine(noFree))
        // 只有总容量：剩余 = 容量 - 已用
        val quota = idle.usage.copy(provider = SyncModel.ProviderUsage(used = 1024, available = null, quota = 3072))
        assertEquals("已用 1.5 KB · 网盘剩余 2.0 KB", SyncModel.usageLine(idle.copy(usage = quota)))
    }

    @Test
    fun usageDescShowsTimeAndError() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 1, 2)
        val noon = today.atTime(12, 30).toEpochSecond(zone)
        val s = SyncModel.parseStatus(usageJson).let { it.copy(usage = it.usage!!.copy(computedAt = noon)) }
        assertEquals("统计于今天 12:30；上次统计失败：超时", SyncModel.usageDesc(s, today, zone))
        assertEquals("统计于今天 12:30", SyncModel.usageDesc(s.copy(usageError = null), today, zone))
        assertEquals("上次统计失败：超时", SyncModel.usageDesc(s.copy(usage = null), today, zone))
        assertEquals("", SyncModel.usageDesc(s.copy(usage = null, usageError = null), today, zone))
    }

    @Test
    fun officialUsageRowsMatchAccountLine() {
        val o = SyncModel.Official(used = 3L * 1024 * 1024, quota = 500L * 1024 * 1024)
        assertEquals("3.0 MB / 500.0 MB", SyncModel.officialUsageLine(o))
        assertEquals(
            listOf("已用" to "3.0 MB", "剩余" to "497.0 MB", "总容量" to "500.0 MB"),
            SyncModel.officialUsageRows(o),
        )
    }

    @Test
    fun usageRowsFullDetail() {
        val u = SyncModel.parseStatus(usageJson).usage!!
        val roster = listOf(Device("d1", "我的手机"))
        assertEquals(
            listOf(
                "合计" to "1.5 KB",
                "文件数据" to "2.0 KB",
                "其中等待回收的旧版本" to "512 B",
                "我的手机" to "学习数据 1.0 KB · 打字统计 10 B",
                "已移除的设备（gone）" to "学习数据 0 B · 打字统计 2.0 KB",
                "其他" to "100 B",
                "此目录已用" to "3.0 MB",
                "网盘剩余" to "1.0 GB",
            ),
            SyncModel.usageRows(u, roster),
        )
    }

    @Test
    fun usageRowsUnknownUnreferencedAndNoProvider() {
        val u = SyncModel.Usage(total = 1, blobs = 1, blobsUnreferenced = null, devices = emptyList(), other = 0, provider = null)
        val rows = SyncModel.usageRows(u, emptyList())
        assertEquals("暂时无法统计", rows.first { it.first == "其中等待回收的旧版本" }.second)
        assertFalse(rows.any { it.first == "此目录已用" })
    }

    @Test
    fun usageRowsWebdavOnlyUsedAndFree() {
        val webdav = SyncModel.Usage(provider = SyncModel.ProviderUsage(used = 1024, available = 2048, quota = null))
        val labels = SyncModel.usageRows(webdav, emptyList()).map { it.first }
        assertTrue("此目录已用" in labels && "网盘剩余" in labels)
        assertFalse("总容量" in labels)
        val official = SyncModel.Usage(provider = SyncModel.ProviderUsage(used = 1024, available = null, quota = 4096))
        assertEquals("总容量", SyncModel.usageRows(official, emptyList()).last().first)
    }

    @Test
    fun deviceUsageLabelRules() {
        val roster = listOf(Device("a", "手机"), Device("b", "", readable = false), Device("c", "  "))
        assertEquals("手机", SyncModel.deviceUsageLabel("a", roster))
        assertEquals("b", SyncModel.deviceUsageLabel("b", roster))
        assertEquals("c", SyncModel.deviceUsageLabel("c", roster))
        assertEquals("已移除的设备（x）", SyncModel.deviceUsageLabel("x", roster))
        // 名册没取到：只显示设备号
        assertEquals("x", SyncModel.deviceUsageLabel("x", emptyList()))
    }

    @Test
    fun devicesSummaryCountsGroupsAndPurge() {
        val d = SyncModel.Device(id = "a", group = "g1")
        assertEquals("读取中…", SyncModel.devicesSummary(emptyList(), "", 0))
        assertEquals("读取失败", SyncModel.devicesSummary(emptyList(), "超时", 0))
        assertEquals("共 1 台", SyncModel.devicesSummary(listOf(d), "超时", 0))
        val two = listOf(d, d.copy(id = "b"), d.copy(id = "c", group = "g2"))
        assertEquals("共 3 台 · 2 组", SyncModel.devicesSummary(two, "", 0))
        assertEquals("共 3 台 · 2 组 · 有数据待清理", SyncModel.devicesSummary(two, "", 1))
        for (t in listOf(SyncModel.devicesSummary(two, "", 12), SyncModel.RECONFIGURE_DESC, SyncModel.ACCOUNT_CENTER_DESC, SyncModel.RELOGIN_DESC)) {
            assertTrue(t, t.length <= 20)
        }
    }

    @Test
    fun accountCenterOnlyForOfficialHttps() {
        val official = Form(kind = BackendKind.OFFICIAL)
        val st = SyncModel.Status(official = SyncModel.Official(manageUrl = "https://x.example/m"))
        assertEquals("https://x.example/m", SyncModel.accountCenterUrl(official, st))
        assertNull("非官方不出", SyncModel.accountCenterUrl(webdav, st))
        assertNull("只开 https", SyncModel.accountCenterUrl(official, SyncModel.Status(official = SyncModel.Official(manageUrl = "http://x.example/m"))))
        assertNull("还没取到账号状态", SyncModel.accountCenterUrl(official, SyncModel.Status()))
    }

    @Test
    fun usageDetailOnlyAfterCounted() {
        assertFalse(SyncModel.usageHasDetail(SyncModel.Status()))
        assertTrue(SyncModel.usageHasDetail(SyncModel.parseStatus(usageJson)))
    }

    @Test
    fun purgeNestsUnderDevices() {
        assertEquals(SyncFlow.DEVICES.title to SyncFlow.PURGE.title, SyncFlow.openFrom(SyncFlow.PURGE))
        assertEquals(SyncFlow.DEVICES.title to null, SyncFlow.up(SyncFlow.DEVICES.title, SyncFlow.PURGE.title))
        assertEquals(SyncFlow.GROUP.title to SyncFlow.GROUP_JOIN.title, SyncFlow.openFrom(SyncFlow.GROUP_JOIN))
        assertEquals(SyncFlow.GROUP_JOIN, SyncFlow.current(SyncFlow.GROUP.title, SyncFlow.GROUP_JOIN.title))
    }

    @Test
    fun purgeSummaryHidesWhenEmpty() {
        assertEquals("", SyncModel.purgeSummary(emptyList()))
        assertEquals("已移除设备的数据：2 台", SyncModel.purgeSummary(listOf("a", "b")))
    }

    @Test
    fun purgeCommandsOnePerDevice() {
        val steps = SyncModel.purgeSteps(listOf("a", "b"))
        assertEquals(listOf("purge_device", "purge_device"), steps.map { cmd(it).op })
        assertEquals(listOf("a", "b"), steps.map { args(it).getString("device") })
        assertTrue("无法恢复" in SyncModel.PURGE_WARN)
    }

    @Test
    fun purgeFailureTextNamesProgressAndDevice() {
        val devs = listOf("old-a", "old-b", "old-c")
        assertEquals("已清除 1 台，old-b 失败：网络错误", SyncModel.purgeFailure(1, devs, "网络错误"))
        assertEquals("已清除 0 台，old-a 失败：x", SyncModel.purgeFailure(0, devs, "x"))
        assertEquals("已清除 0 台，? 失败：x", SyncModel.purgeFailure(0, emptyList(), "x"))
    }

    @Test
    fun refreshUsageEnabledOnlyWhenIdle() {
        val idle = SyncModel.Status(phase = "idle")
        assertTrue(SyncModel.canRefreshUsage(idle, busy = false))
        assertFalse(SyncModel.canRefreshUsage(idle, busy = true))
        assertFalse(SyncModel.canRefreshUsage(idle.copy(usageBusy = true), busy = false))
        assertFalse(SyncModel.canRefreshUsage(idle.copy(phase = "syncing"), busy = false))
    }

    @Test
    fun intervalDescMentionsLearnedLimit() {
        assertTrue(SyncModel.INTERVAL_DESC.endsWith("学习数据最多每 30 分钟同步一次"))
    }

    @Test
    fun contentDefaultsAllOnAndIsOmittedWhenAllOn() {
        val f = SyncModel.parseForm("""{"settings":{"enabled":true}}""")
        assertEquals(SyncModel.Content(), f.content)
        assertFalse(JSONObject(f.toSettingsJson()).has("content"))
        // 全开时原先写过的 content 也被清掉
        val withOld = SyncModel.parseForm("""{"settings":{"content":{"learned":false}}}""")
        assertFalse(withOld.content.learned)
        assertFalse(JSONObject(withOld.copy(content = SyncModel.Content()).toSettingsJson()).has("content"))
    }

    @Test
    fun contentSwitchOnlyChangesContent() {
        val saved = SyncModel.parseForm(
            """{"settings":{"enabled":true,"interval_min":20,"device_name":"我的手机","future":1,"backend":{"type":"webdav","url":"https://d/","user":"u"}}}""",
        )
        val steps = SyncModel.contentSwitchSteps(saved, SyncModel.Content(stats = false))
        assertEquals(1, steps.size)
        val out = JSONObject((steps[0] as Step.SetSettings).json)
        val c = out.getJSONObject("content")
        assertTrue(c.getBoolean("learned") && c.getBoolean("completion"))
        assertFalse(c.getBoolean("stats"))
        assertEquals(20, out.getInt("interval_min"))
        assertEquals("我的手机", out.getString("device_name"))
        assertEquals(1, out.getInt("future"))
        assertEquals("https://d/", out.getJSONObject("backend").getString("url"))
        // 保存后读回
        assertFalse(SyncModel.parseForm(out.toString()).content.stats)
    }

    // ───────────── 设备名与配置文本 ─────────────

    @Test
    fun displayNamePrefersRosterNameThenSetting() {
        val saved = Form(deviceName = "设置里的名字")
        val st = SyncModel.parseStatus("""{"device":"pixel-8","device_name":"小明的 Pixel"}""")
        assertEquals("小明的 Pixel", st.deviceName)
        assertEquals("小明的 Pixel", SyncModel.displayName(st, saved))
        assertEquals("设置里的名字", SyncModel.displayName(SyncModel.Status(), saved))
        assertEquals("未设置", SyncModel.displayName(SyncModel.Status(), Form()))
    }

    @Test
    fun deviceModelDoesNotRepeatManufacturer() {
        assertEquals("Google Pixel 8", SyncModel.deviceModel("Google", "Pixel 8"))
        assertEquals("xiaomi 14", SyncModel.deviceModel("Xiaomi", "xiaomi 14"))
        assertEquals("sdk_gphone64_x86_64", SyncModel.deviceModel("", "sdk_gphone64_x86_64"))
        assertEquals("HUAWEI", SyncModel.deviceModel(" HUAWEI ", ""))
    }

    @Test
    fun linkPassphraseDetectionToleratesChatNoise() {
        assertFalse(SyncModel.linkNeedsPassphrase("windinput-sync#AAAA"))
        assertTrue(SyncModel.linkNeedsPassphrase("windinput-sync#e1.AAAA"))
        // 前缀前有别的文字、大小写不同、中间插了空格换行与零宽字符
        assertTrue(SyncModel.linkNeedsPassphrase("配置：WindInput-Sync #\n e\u200B1.AAAA"))
        assertFalse(SyncModel.linkNeedsPassphrase("e1.AAAA"))
        assertFalse(SyncModel.linkNeedsPassphrase(""))
    }

    @Test
    fun inspectValidatesBeforeSendingAndImportPassesTextThrough() {
        assertEquals(Plan.Invalid("请粘贴配置文本"), SyncModel.inspectLinkSteps("  ", ""))
        assertEquals(Plan.Invalid(SyncModel.LINK_ERR_BROKEN), SyncModel.inspectLinkSteps("abcd-efgh", ""))

        val plain = runSteps(SyncModel.inspectLinkSteps(" windinput-sync#XYZ\n", ""))
        assertEquals("inspect_link", cmd(plain.single()).op)
        // 原文交给核心解析，不加口令时不带该字段
        assertEquals(" windinput-sync#XYZ\n", args(plain[0]).getString("link"))
        assertFalse(args(plain[0]).has("passphrase"))

        // 口令原样透传；解析一律带 reveal，用来预填向导
        val withPass = runSteps(SyncModel.inspectLinkSteps("windinput-sync#e1.XYZ", " p w "))
        assertEquals(" p w ", args(withPass[0]).getString("passphrase"))
        assertTrue(args(withPass[0]).getBoolean("reveal"))
    }

    @Test
    fun inspectReplyDecidesPassphraseOrConfirm() {
        val need = SyncModel.parseInspect("""{"encrypted":true,"error_code":"need_passphrase","error":"这段配置文本设了口令，请输入口令"}""")
        assertEquals(SyncModel.LinkInspect.NeedPassphrase(SyncModel.LINK_ERR_NEED_PASSPHRASE), need)
        val bad = SyncModel.parseInspect("""{"encrypted":true,"error_code":"bad_passphrase","error":"口令不对"}""")
        assertEquals(SyncModel.LinkInspect.NeedPassphrase("口令不对"), bad)
        assertEquals(
            SyncModel.LinkInspect.Bad(SyncModel.LINK_ERR_BROKEN),
            SyncModel.parseInspect("""{"error_code":"broken","error":"配置文本不完整或已损坏，请重新复制完整内容"}"""),
        )
        assertTrue(SyncModel.parseInspect("""{"encrypted":false,"error_code":"too_new","error":"x"}""") is SyncModel.LinkInspect.Bad)
        assertTrue(SyncModel.parseInspect("坏的") is SyncModel.LinkInspect.Bad)
        // 核心没报 too_new 的未知类型也按版本过新提示
        assertEquals(
            SyncModel.LinkInspect.Bad(SyncModel.LINK_ERR_TOO_NEW),
            SyncModel.parseInspect("""{"encrypted":false,"backend":{"type":"future"}}"""),
        )

        val dav = SyncModel.parseInspect(
            """{"encrypted":true,"backend":{"type":"webdav","url":"https://dav.example.com/d/","user":"u1"},"skip_cert_verify":true}""",
        ) as SyncModel.LinkInspect.Ok
        assertEquals(SyncModel.LinkInspect.Ok(true, BackendKind.WEBDAV, "https://dav.example.com/d/", "u1", true), dav)
        val s3 = SyncModel.parseInspect(
            """{"encrypted":false,"backend":{"type":"s3","endpoint":"https://s3.x","region":"","bucket":"b","prefix":"p","access_key_id":"AK","path_style":false},"skip_cert_verify":false}""",
        ) as SyncModel.LinkInspect.Ok
        assertEquals("https://s3.x · b/p", s3.location)
        assertEquals("AK", s3.account)
    }

    @Test
    fun importConfirmShowsStorageAndWarnsWhenReplacing() {
        val p = SyncModel.LinkInspect.Ok(true, BackendKind.WEBDAV, "https://dav.example.com/d/", "u1", true)
        val fresh = SyncModel.importConfirmText(p, configured = false)
        assertTrue("https://dav.example.com/d/" in fresh && "u1" in fresh && "跳过证书验证" in fresh)
        assertTrue(SyncModel.LINK_TRUST_WARN in fresh)
        assertFalse(SyncModel.LINK_REPLACE_WARN in fresh)
        assertTrue(SyncModel.LINK_REPLACE_WARN in SyncModel.importConfirmText(p, configured = true))
        assertFalse("跳过证书验证" in SyncModel.importConfirmText(p.copy(skipCertVerify = false), false))
    }

    @Test
    fun exportChecksPassphraseLengthAndReadsEncryptedFlag() {
        assertFalse(JSONObject(SyncModel.exportLinkArgs("")).has("passphrase"))
        assertFalse(JSONObject(SyncModel.exportLinkArgs("   ")).has("passphrase"))
        assertEquals(Plan.Invalid("口令至少 8 个字符"), SyncModel.exportLinkSteps("1234567"))
        assertEquals("12345678", args(runSteps(SyncModel.exportLinkSteps("12345678"))[0]).getString("passphrase"))
        // 中文按字符计；先去首尾空白再数
        assertEquals(null, SyncModel.checkPassphrase("八个汉字的口令啊"))
        assertEquals("口令至少 8 个字符", SyncModel.checkPassphrase("  1234567  "))
        assertEquals(null, SyncModel.checkPassphrase(" 12345678 "))
        assertTrue(SyncModel.exportCopiedText(true).endsWith("粘贴后请清空剪贴板"))
        assertFalse(args(runSteps(SyncModel.exportLinkSteps(""))[0]).has("passphrase"))
        assertEquals("windinput-sync#e1.X" to true, SyncModel.exportReply("""{"link":"windinput-sync#e1.X","encrypted":true}"""))
        assertNull(SyncModel.exportReply("""{"link":""}"""))
        assertNull(SyncModel.exportReply("坏的"))
        assertTrue("已加口令" in SyncModel.exportCopiedText(true))
        assertTrue("未加口令" in SyncModel.exportCopiedText(false))
    }

    @Test
    fun importFailuresUnknownIsNoticeOthersShownAsIs() {
        assertEquals(SyncModel.IMPORT_UNKNOWN to true, SyncModel.importLinkFailure(SyncModel.IMPORT_UNKNOWN))
        assertEquals("正在同步，请稍后再试" to true, SyncModel.importLinkFailure("正在同步，请稍后再试"))
        assertEquals("口令不对" to false, SyncModel.importLinkFailure("口令不对"))
        assertEquals("同步密钥不对" to false, SyncModel.importLinkFailure("同步密钥不对"))
        assertEquals("导入配置文本失败：认证失败：401" to false, SyncModel.importLinkFailure("认证失败：401"))
        val adopt = "配置已导入，但读取同步设置失败：权限不足"
        assertEquals(adopt to false, SyncModel.importLinkFailure(adopt))
    }

    // ───────────── 官方同步 ─────────────

    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 1, 10)

    @Test
    fun selectableHasOfficialFirst() {
        assertEquals(BackendKind.OFFICIAL, BackendKind.selectable.first())
        assertEquals("官方同步", BackendKind.OFFICIAL.label)
        assertEquals("用清风账号登录，空间由清风托管", BackendKind.OFFICIAL.desc)
        assertEquals(BackendKind.OFFICIAL, BackendKind.of("official"))
    }

    @Test
    fun officialFormRoundTrip() {
        val f = SyncModel.parseForm("""{"settings":{"enabled":true,"backend":{"type":"official","account_id":" u1 ","account":"a***@example.com"},"x_new":1}}""")
        assertEquals(BackendKind.OFFICIAL, f.kind)
        assertEquals(" u1 ", f.officialAccountId)
        assertFalse(f.backendBlank)
        val b = JSONObject(f.toSettingsJson()).getJSONObject("backend")
        assertEquals("official", b.getString("type"))
        assertEquals("u1", b.getString("account_id"))
        assertEquals("a***@example.com", b.getString("account"))
        assertEquals(1, JSONObject(f.toSettingsJson()).getInt("x_new"))
        // 没登录过：账号号为空算未配置
        assertTrue(Form(kind = BackendKind.OFFICIAL).backendBlank)
        assertEquals("官方同步 · a***@example.com", SyncModel.storageBrief(f.copy(officialAccountId = "u1")))
        assertEquals("官方同步", SyncModel.storageBrief(f.copy(officialAccount = "")))
    }

    @Test
    fun parseStatusOfficialAndLogin() {
        val s = SyncModel.parseStatus(
            """{"phase":"idle","official":{"account":"a***@example.com","used":1048576,"quota":5242880,"state":"active","expires_at":1800000000,"manage_url":"https://x.example/m"},
            "login":{"id":3,"state":"waiting","method":"app","url":"https://x.example/auth","user_code":"","expires_at":1800000300,"account_id":"","error":""}}""",
        )
        val o = s.official!!
        assertEquals(1048576L, o.used)
        assertEquals(5242880L, o.quota)
        assertEquals(1800000000L, o.expiresAt)
        assertNull(o.purgeAt)
        assertEquals("https://x.example/m", o.manageUrl)
        assertEquals("waiting", s.login!!.state)
        assertEquals("https://x.example/auth", s.login!!.url)
        assertEquals(3L, s.login!!.id)
        assertEquals(1800000300L, s.login!!.expiresAt)
        val none = SyncModel.parseStatus("""{"phase":"idle"}""")
        assertNull(none.official)
        assertNull(none.login)
    }

    @Test
    fun officialUsageDescStates() {
        val base = SyncModel.Official(used = 1024, quota = 4096, state = "active", expiresAt = 1800000000L, purgeAt = 1800086400L)
        assertEquals("1.0 KB / 4.0 KB", SyncModel.officialUsageLine(base))
        assertEquals("到期日 2027-01-15", SyncModel.officialUsageDesc(base, today, zone))
        assertEquals("", SyncModel.officialUsageDesc(base.copy(expiresAt = null), today, zone))
        assertEquals("云端空间已满，新改动暂不上传", SyncModel.officialUsageDesc(base.copy(used = 4096), today, zone))
        assertEquals("官方同步已到期，云端数据只读，2027-01-16 删除", SyncModel.officialUsageDesc(base.copy(state = "read_only"), today, zone))
        assertEquals("官方同步已到期，云端数据只读", SyncModel.officialUsageDesc(base.copy(state = "read_only", purgeAt = null), today, zone))
        assertEquals("尚未开通官方同步，请到账号中心查看", SyncModel.officialUsageDesc(base.copy(state = "none"), today, zone))
        assertEquals("", SyncModel.officialUsageDesc(base.copy(state = "purged"), today, zone))
        assertTrue(SyncModel.officialUsageWarns(base.copy(state = "read_only")))
        assertTrue(SyncModel.officialUsageWarns(base.copy(used = 4096)))
        assertFalse(SyncModel.officialUsageWarns(base))
        assertTrue(SyncModel.officialWritable(base))
        for (st in listOf("read_only", "purged", "none")) assertFalse(SyncModel.officialWritable(base.copy(state = st)))
    }

    @Test
    fun loginStartStepsUseAppMethod() {
        val a = args(SyncModel.loginStartSteps(null)[0])
        assertEquals("login_start", cmd(SyncModel.loginStartSteps(null)[0]).op)
        assertEquals("app", a.getString("method"))
        assertFalse(a.has("expect_account"))
        assertFalse(args(SyncModel.loginStartSteps("")[0]).has("expect_account"))
        assertEquals("u1", args(SyncModel.loginStartSteps("u1")[0]).getString("expect_account"))
    }

    @Test
    fun bindStepsSaveEnabledThenTest() {
        val steps = SyncModel.bindSteps(Form(raw = """{"x":1}"""), "u1", "a***@example.com")
        assertEquals(3, steps.size)
        val j = JSONObject((steps[0] as Step.SetSettings).json)
        assertTrue(j.getBoolean("enabled"))
        assertEquals("u1", j.getJSONObject("backend").getString("account_id"))
        assertEquals("test_connection", cmd(steps[1]).op)
        assertEquals(Step.ReadStatus, steps[2])
    }

    @Test
    fun bindStepsKeepEnabledSkipsTest() {
        val steps = SyncModel.bindSteps(Form(enabled = false, kind = BackendKind.OFFICIAL, officialAccountId = "old"), "u2", "b***@example.com", keepEnabled = true)
        assertEquals(1, steps.size)
        val j = JSONObject((steps[0] as Step.SetSettings).json)
        assertFalse(j.getBoolean("enabled"))
        assertEquals("u2", j.getJSONObject("backend").getString("account_id"))
    }

    @Test
    fun needsLoginWhenNoSecretOrReloginError() {
        val saved = Form(kind = BackendKind.OFFICIAL, officialAccountId = "u1")
        assertTrue(SyncModel.needsLogin(saved, SyncModel.Status(hasSecret = false)))
        assertFalse(SyncModel.needsLogin(saved, SyncModel.Status(hasSecret = true)))
        assertTrue(SyncModel.needsLogin(saved, SyncModel.Status(hasSecret = true, lastError = SyncModel.RELOGIN)))
        // 整串比对，与设置端一致
        assertFalse(SyncModel.needsLogin(saved, SyncModel.Status(hasSecret = true, lastError = " ${SyncModel.RELOGIN} ")))
        assertFalse(SyncModel.needsLogin(Form(), SyncModel.Status(hasSecret = false)))
    }

    @Test
    fun callbackUriAccepted() {
        assertTrue(SyncModel.isOAuthCallback("com.windinput.ime:/oauth/callback"))
        assertTrue(SyncModel.isOAuthCallback("com.windinput.ime:/oauth/callback?code=c&state=s"))
        assertTrue(SyncModel.isOAuthCallback("com.windinput.ime:/oauth/callback?error=access_denied&state=s"))
        for (bad in listOf(
            "",
            "坏的 地址",
            "https://windinput.com/oauth/callback?code=c",
            "com.windinput.imex:/oauth/callback?code=c",
            "com.windinput.ime:/oauth/callback2?code=c",
            "com.windinput.ime:/oauth/callback/x?code=c",
            "com.windinput.ime:/oauth?code=c",
            "com.windinput.ime:/other",
            "com.windinput.ime:oauth/callback?code=c",
            "com.windinput.ime://oauth/callback?code=c",
            "com.windinput.ime://evil.example.com/oauth/callback?code=c",
            "com.windinput.ime:/oauth/../oauth/callback?code=c",
        )) {
            assertFalse(bad, SyncModel.isOAuthCallback(bad))
        }
    }

    @Test
    fun officialWizardGoesThroughLogin() {
        assertEquals(WizStep.LOGIN, SyncModel.nextStep(WizStep.STORAGE, false, "official", false))
        assertEquals(2, WizStep.LOGIN.number(false))
        assertEquals(WizStep.KEY, SyncModel.nextStep(WizStep.LOGIN, false, "", false))
        assertEquals(WizStep.CONTENT, SyncModel.nextStep(WizStep.LOGIN, true, "", true))
        assertEquals(WizStep.CONTENT, SyncModel.nextStep(WizStep.LOGIN, true, "", false))
        assertEquals(WizStep.STORAGE, SyncModel.backStep(WizStep.LOGIN))
        assertEquals("本机此前已加入，同步已重新开启。", SyncModel.doneText(WizStep.LOGIN, ""))
        assertTrue("仍处于关闭" in SyncModel.doneText(WizStep.LOGIN, "relogin_off"))
        assertEquals("已重新登录，同步会继续。", SyncModel.doneText(WizStep.LOGIN, "relogin"))
        // 官方同步没有地址与密码要填
        assertNull(SyncModel.checkWizardStorage(Form(), Form(kind = BackendKind.OFFICIAL), false, ""))
    }

    @Test
    fun officialNeverSendsSecret() {
        val f = Form(kind = BackendKind.OFFICIAL, officialAccountId = "u1", officialAccount = "a***@x.com")
        val steps = SyncModel.wizardTestSteps(f, "pw")
        assertTrue(steps.none { it is Step.Command && it.op == "set_secret" })
        assertEquals(SyncModel.bindSteps(f, "u1", "a***@x.com"), steps)
    }

    @Test
    fun loginStartStepsDeviceMethod() {
        val a = args(SyncModel.loginStartSteps("u1", method = "device")[0])
        assertEquals("device", a.getString("method"))
        assertEquals("u1", a.getString("expect_account"))
    }

    @Test
    fun loginEventOnlyForOwnWaitingLogin() {
        val ok = SyncModel.Login(state = "ok", method = "app", accountId = "u1", account = "a***@x.com")
        val waiting = SyncModel.LoginPhase.WAITING
        assertEquals(SyncModel.LoginEvent.Ok("u1", "a***@x.com"), SyncModel.loginEvent(waiting, "app", ok, busy = false))
        // 有命令在途先不动；不是这次发起的方式、不在等待中都不看
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(waiting, "app", ok, busy = true))
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(waiting, "device", ok, busy = false))
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(SyncModel.LoginPhase.STARTING, "app", ok, busy = false))
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(waiting, "app", null, busy = false))
        val err = SyncModel.Login(state = "error", method = "app", error = "已取消")
        assertEquals(SyncModel.LoginEvent.Failed("已取消"), SyncModel.loginEvent(waiting, "app", err, busy = true))
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(waiting, "app", ok.copy(state = "waiting"), busy = false))
    }

    @Test
    fun otherAccountHintOnlyWhenReconfiguringOfficial() {
        val saved = Form(kind = BackendKind.OFFICIAL, officialAccountId = "u1")
        assertEquals(SyncModel.SWITCH_ACCOUNT_HINT, SyncModel.loginErrorHint(saved, SyncModel.LINK_ERR_OTHER_ACCOUNT, linkMode = false))
        assertEquals("", SyncModel.loginErrorHint(saved, SyncModel.LINK_ERR_OTHER_ACCOUNT, linkMode = true))
        assertEquals("", SyncModel.loginErrorHint(webdav, SyncModel.LINK_ERR_OTHER_ACCOUNT, linkMode = false))
        assertEquals("", SyncModel.loginErrorHint(saved, "已取消", linkMode = false))
        assertEquals("要换用其他账号，请先在同步页清除同步配置", SyncModel.SWITCH_ACCOUNT_HINT)
    }

    @Test
    fun parseInspectOfficial() {
        val v = SyncModel.parseInspect(
            """{"encrypted":false,"backend":{"type":"official","account_id":"u1","account":"a***@x.com"},"skip_cert_verify":false}""",
        ) as SyncModel.LinkInspect.Ok
        assertEquals(BackendKind.OFFICIAL, v.kind)
        assertEquals("a***@x.com", v.location)
        assertEquals("u1", v.accountId)
        assertEquals("", v.account)
        val text = SyncModel.importConfirmText(v, configured = false)
        assertTrue("官方同步：a***@x.com" in text)
        assertFalse("用户名" in text)
    }

    @Test
    fun officialLinkErrorsShownAsIs() {
        assertEquals(SyncModel.LINK_NEED_LOGIN to false, SyncModel.importLinkFailure(SyncModel.LINK_NEED_LOGIN))
        assertEquals(SyncModel.LINK_ERR_OTHER_ACCOUNT to false, SyncModel.importLinkFailure(SyncModel.LINK_ERR_OTHER_ACCOUNT))
    }

    @Test
    fun accountCenterOnlyHttps() {
        assertTrue(SyncModel.isHttpsUrl("https://account.example.com/sync"))
        assertTrue(SyncModel.isHttpsUrl("HTTPS://account.example.com"))
        assertFalse(SyncModel.isHttpsUrl("http://account.example.com"))
        assertFalse(SyncModel.isHttpsUrl("javascript:alert(1)"))
        assertFalse(SyncModel.isHttpsUrl("intent://x#Intent;end"))
        assertFalse(SyncModel.isHttpsUrl("https://"))
        assertFalse(SyncModel.isHttpsUrl(""))
    }

    @Test
    fun fingerprintByAccountId() {
        val a = Form(kind = BackendKind.OFFICIAL, officialAccountId = "u1", officialAccount = "a***@x.com")
        // 只换显示邮箱不算换位置；换账号号才算
        assertFalse(SyncModel.backendLocationChanged(a, a.copy(officialAccount = "b***@x.com")))
        assertTrue(SyncModel.backendLocationChanged(a, a.copy(officialAccountId = "u2")))
        assertTrue(SyncModel.backendLocationChanged(a, Form(kind = BackendKind.WEBDAV, wdUrl = "https://d")))
    }

    @Test
    fun loginEventMatchesReplyIdAndExpires() {
        val waiting = SyncModel.LoginPhase.WAITING
        val ok = SyncModel.Login(id = 5, state = "ok", method = "app", accountId = "u1", account = "a***")
        assertEquals(SyncModel.LoginEvent.Ok("u1", "a***"), SyncModel.loginEvent(waiting, "app", ok, busy = false, loginId = 5))
        // 编号不同（上一次登录的 ok / error）不看
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(waiting, "app", ok, busy = false, loginId = 6))
        val err = SyncModel.Login(id = 4, state = "error", method = "app", error = "已取消登录")
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(waiting, "app", err, busy = false, loginId = 5))
        // 截止时间已过仍在等：超时
        val w = SyncModel.Login(id = 5, state = "waiting", method = "app", expiresAt = 100)
        assertEquals(SyncModel.LoginEvent.Expired, SyncModel.loginEvent(waiting, "app", w, busy = false, loginId = 5, now = 100))
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(waiting, "app", w, busy = false, loginId = 5, now = 99))
        assertEquals(SyncModel.LoginEvent.None, SyncModel.loginEvent(waiting, "app", w.copy(expiresAt = 0), busy = false, loginId = 5, now = 1000))
        assertEquals("登录已超时，请重试", SyncModel.LOGIN_TIMED_OUT)
    }

    @Test
    fun linkOfOtherOfficialAccountRefusedBeforeLogin() {
        val p = SyncModel.parseInspect(
            """{"encrypted":false,"backend":{"type":"official","account_id":"u2","account":"b***@x.com"}}""",
        ) as SyncModel.LinkInspect.Ok
        val saved = Form(kind = BackendKind.OFFICIAL, officialAccountId = "u1")
        assertTrue(SyncModel.linkSwitchesAccount(saved, p))
        assertFalse(SyncModel.linkSwitchesAccount(saved.copy(officialAccountId = "u2"), p))
        assertFalse(SyncModel.linkSwitchesAccount(webdav, p))
        assertFalse(SyncModel.linkSwitchesAccount(Form(kind = BackendKind.OFFICIAL), p))
        assertEquals("配置文本属于另一个账号。要换用其他账号，请先在同步页清除同步配置", SyncModel.LINK_SWITCH_ACCOUNT)
    }

    @Test
    fun officialIgnoresSkipCert() {
        val steps = SyncModel.bindSteps(webdav.copy(skipCertVerify = true), "u1", "a***")
        assertFalse(JSONObject((steps[0] as Step.SetSettings).json).has("skip_cert_verify"))
        val f = Form(kind = BackendKind.OFFICIAL, officialAccountId = "u1", officialAccount = "a***", skipCertVerify = true)
        assertEquals("官方同步 · a***", SyncModel.storageSummary(f))
        val p = SyncModel.parseInspect(
            """{"encrypted":false,"backend":{"type":"official","account_id":"u1","account":"a***"},"skip_cert_verify":true}""",
        ) as SyncModel.LinkInspect.Ok
        assertFalse("跳过证书验证" in SyncModel.importConfirmText(p, configured = false))
    }

    @Test
    fun wizardDefaultsToOfficialWhenUnconfigured() {
        assertEquals(BackendKind.OFFICIAL, SyncModel.wizardForm(Form()).kind)
        assertEquals(BackendKind.WEBDAV, SyncModel.wizardForm(webdav).kind)
        val official = Form(kind = BackendKind.OFFICIAL, officialAccountId = "u1")
        assertEquals(official, SyncModel.wizardForm(official))
    }

    @Test
    fun browserOpenFailureCarriesReason() {
        assertEquals("无法打开浏览器（没有可用的浏览器），可改用验证码登录", SyncModel.browserOpenFailed("没有可用的浏览器"))
    }

    // ── 同步内容：资源类开关 ──

    @Test
    fun resourceSwitchesDefaultOnRoundTripAndKeepOlderSettings() {
        val old = SyncModel.parseForm("""{"settings":{"content":{"stats":false}}}""")
        assertTrue(old.content.schemas && old.content.themes && old.content.extensions)
        val off = Form(content = SyncModel.Content(themes = false, schemas = false))
        val c = JSONObject(off.toSettingsJson()).getJSONObject("content")
        assertFalse(c.getBoolean("themes") || c.getBoolean("schemas"))
        assertTrue(c.getBoolean("extensions") && c.getBoolean("learned"))
        assertEquals(off.content, SyncModel.parseForm(off.toSettingsJson()).content)
    }

    @Test
    fun wizardStepNumbersFollowWhereContentSits() {
        // 加入已有库：密钥 → 内容 → 身份
        assertEquals(listOf(1, 2, 3, 4, 5), listOf(WizStep.STORAGE, WizStep.TEST, WizStep.KEY, WizStep.CONTENT, WizStep.IDENTITY).map { it.number(false) })
        // 远端为空或已加入：内容在密钥、身份之前
        assertEquals(3, WizStep.CONTENT.number(true))
        assertEquals(4, WizStep.KEY.number(true))
        assertEquals(4, WizStep.IDENTITY.number(true))
        assertNull(WizStep.DONE.number(true))
    }

    @Test
    fun maskKeepsHostAndHidesPathAndAccount() {
        assertEquals("m***", SyncModel.maskWord("me"))
        assertEquals("a***@example.com", SyncModel.maskWord("alice@example.com"))
        assertEquals("", SyncModel.maskWord(""))
        assertEquals("https://dav.jianguoyun.com/d***/W***", SyncModel.maskUrl("https://dav.jianguoyun.com/dav/WindInput"))
        assertEquals("http://192.168.5.51:8080", SyncModel.maskUrl("http://192.168.5.51:8080"))
        assertEquals("https://host.example.com/x***", SyncModel.maskUrl("https://u:pw@host.example.com/x?token=1"))
        assertFalse("pw" in SyncModel.maskUrl("https://u:pw@host.example.com/x?token=1"))
    }

    @Test
    fun cloudContentLineCoversWaitingEmptyAndKnown() {
        assertTrue("正在统计" in SyncModel.cloudContentLine(null, false))
        assertTrue("正在统计" in SyncModel.cloudContentLine(SyncModel.Usage(total = 1), true))
        assertTrue("还没有数据" in SyncModel.cloudContentLine(SyncModel.Usage(), false))
        assertEquals("云端已占用 4.0 KB。", SyncModel.cloudContentLine(SyncModel.Usage(total = 4096), false))
        val l = SyncModel.cloudContentLine(SyncModel.Usage(total = 4096, resources = SyncModel.ResourceUsage(schemas = 1, themes = 2048)), false)
        assertTrue("方案 1 B" in l && "主题 2.0 KB" in l && "扩展 0 B" in l)
    }

    @Test
    fun usageParsesResourcesAndRowsListThem() {
        val st = SyncModel.parseStatus("""{"usage":{"total":3000,"blobs":2000,"resources":{"themes":2000,"schemas":10}}}""")
        val r = st.usage!!.resources!!
        assertEquals(2000L, r.themes)
        assertEquals(0L, r.extensions)
        val labels = SyncModel.usageRows(st.usage!!, emptyList()).map { it.first }
        assertTrue("其中方案" in labels && "其中主题" in labels)
        assertNull(SyncModel.parseStatus("""{"usage":{"total":1}}""").usage!!.resources)
    }

    @Test
    fun localSizesSumResourceDirsIncludingMobileSkins() {
        val root = kotlin.io.path.createTempDirectory("sync-sizes").toFile()
        try {
            fun w(path: String, n: Int) = java.io.File(root, path).apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(n))
            w("themes/a/theme.toml", 100)
            w("mobile/skins/x/skin.toml", 400)
            w("schemas/w.schema.yaml", 7)
            w("data/wubi/user.dict.yaml", 9999)
            assertEquals(SyncModel.LocalSizes(schemas = 7, themes = 500, extensions = 0), SyncModel.localSizes(root))
            assertEquals(SyncModel.LocalSizes(), SyncModel.localSizes(java.io.File(root, "missing")))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun resourceDescMarksLargeOnes() {
        assertEquals("说明 · 本机 2.0 KB", SyncModel.resourceDesc("说明", 2048))
        assertTrue(SyncModel.resourceDesc("说明", SyncModel.LARGE_LOCAL_BYTES).endsWith("，较大"))
    }

    @Test
    fun harmonyDevicesAreSameClassAsPhones() {
        for (p in listOf("android", "harmonyos", "harmonyos_pc")) assertTrue(p, SyncModel.isSameClass(p))
        for (p in listOf("windows", "macos", "linux", "")) assertFalse(p, SyncModel.isSameClass(p))
        assertEquals("HarmonyOS", SyncModel.platformText("harmonyos"))
        assertEquals("HarmonyOS 电脑", SyncModel.platformText("harmonyos_pc"))
    }

    // ── 向导页顶与按钮 ──

    @Test
    fun wizHeadNumbersAndTitles() {
        val first = SyncModel.wizHead(WizStep.STORAGE, false, false, false, reconfigure = false)
        assertEquals("第 1/5 步 · 连接存储", first.heading)
        assertEquals(SyncModel.WIZ_INFO_FIRST, first.info)
        assertEquals(SyncModel.WIZ_INFO_RECONFIGURE, SyncModel.wizHead(WizStep.STORAGE, false, false, false, reconfigure = true).info)
        assertEquals("第 2/5 步 · 登录清风账号", SyncModel.wizHead(WizStep.LOGIN, false, false, false, false).heading)
        // 内容步与密钥步的顺序随远端有无库变化
        assertEquals("第 3/5 步 · 同步内容", SyncModel.wizHead(WizStep.CONTENT, true, false, false, false).heading)
        assertEquals("第 3/5 步 · 加入同步库", SyncModel.wizHead(WizStep.KEY, false, false, true, false).heading)
        assertEquals("第 4/5 步 · 生成同步密钥", SyncModel.wizHead(WizStep.KEY, true, false, false, false).heading)
        assertEquals("第 4/5 步 · 创建同步库", SyncModel.wizHead(WizStep.KEY, true, true, false, false).heading)
        val done = SyncModel.wizHead(WizStep.DONE, false, false, false, false)
        assertEquals("设置完成", done.heading)
        assertNull(done.lead)
    }

    /** 页顶说明一行写得下，长的进 ⓘ */
    @Test
    fun wizLeadsAreShort() {
        for (step in WizStep.entries) for (remoteInit in listOf(false, true)) {
            val lead = SyncModel.wizHead(step, false, false, remoteInit, false).lead ?: continue
            assertTrue("$step $lead", lead.length <= 20)
        }
        for (t in listOf(SyncModel.ID_MINE_DESC, SyncModel.ID_RESTORE_DESC, SyncModel.ID_JOIN_DESC, SyncModel.ID_NEW_GROUP_DESC, SyncModel.idNewDeviceDesc("pixel"))) {
            assertTrue(t, t.length <= 24)
        }
    }

    @Test
    fun wizPrimaryPerStep() {
        assertNull("登录步自动往下走", SyncModel.wizPrimaryText(WizStep.LOGIN, false, false, false, false))
        assertEquals("下一步", SyncModel.wizPrimaryText(WizStep.STORAGE, false, false, false, false))
        assertEquals("确定", SyncModel.wizPrimaryText(WizStep.IDENTITY, false, false, false, false))
        assertEquals("完成", SyncModel.wizPrimaryText(WizStep.DONE, false, false, false, false))
        assertEquals("生成同步密钥", SyncModel.wizPrimaryText(WizStep.KEY, false, false, false, false))
        assertEquals("用这把密钥建库", SyncModel.wizPrimaryText(WizStep.KEY, false, false, true, false))
        assertEquals("创建同步库", SyncModel.wizPrimaryText(WizStep.KEY, false, false, false, true))
        assertEquals("下一步", SyncModel.wizPrimaryText(WizStep.KEY, false, true, false, false))
        assertEquals("下一步", SyncModel.wizPrimaryText(WizStep.KEY, true, false, false, false))
    }

    @Test
    fun wizPrimaryEnabledRules() {
        fun en(step: WizStep, busy: Boolean = false, testOk: Boolean = false, remoteInit: Boolean = false, newKey: Boolean = false, ack: Boolean = false, id: Boolean = false) =
            SyncModel.wizPrimaryEnabled(step, busy, testOk, remoteInit, newKey, ack, id)
        assertTrue(en(WizStep.STORAGE))
        assertFalse("忙时都不可点", en(WizStep.STORAGE, busy = true))
        assertFalse(en(WizStep.TEST))
        assertTrue(en(WizStep.TEST, testOk = true))
        assertFalse(en(WizStep.LOGIN))
        assertTrue("还没生成：主按钮就是生成", en(WizStep.KEY))
        assertFalse("生成后没勾已保存", en(WizStep.KEY, newKey = true))
        assertTrue(en(WizStep.KEY, newKey = true, ack = true))
        assertTrue(en(WizStep.KEY, remoteInit = true))
        assertFalse(en(WizStep.IDENTITY))
        assertTrue(en(WizStep.IDENTITY, id = true))
        assertTrue(SyncModel.wizShowBack(WizStep.TEST, false))
        assertFalse("显示新密钥时只能往前", SyncModel.wizShowBack(WizStep.KEY, true))
        assertFalse(SyncModel.wizShowBack(WizStep.STORAGE, false))
        assertFalse(SyncModel.wizShowBack(WizStep.DONE, false))
    }
}
