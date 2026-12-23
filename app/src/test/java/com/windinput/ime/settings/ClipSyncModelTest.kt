package com.windinput.ime.settings

import com.windinput.ime.settings.ClipSyncModel.Bad
import com.windinput.ime.settings.ClipSyncModel.JoinFail
import com.windinput.ime.settings.ClipSyncModel.JoinPlan
import com.windinput.ime.settings.ClipSyncModel.SwitchAct
import com.windinput.ime.settings.ClipSyncModel.WinState
import com.windinput.ime.settings.SyncModel.KeyState
import com.windinput.ime.settings.SyncModel.Step
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipSyncModelTest {

    private val webdav = SyncModel.Form(enabled = true, wdUrl = "https://dav.example.com/dav", wdUser = "u")

    @Test
    fun clipSettingsRoundTripAndSurviveOtherWrites() {
        val f = SyncModel.parseForm("""{"settings":{"enabled":false,"clip":{"enabled":true,"auto_write":true}}}""")
        assertEquals(SyncModel.Clip(enabled = true, autoWrite = true), f.clip)
        // 改间隔等其他写入不会把剪贴板开关冲掉
        val o = JSONObject(f.copy(intervalMin = 30).toSettingsJson())
        assertTrue(o.getJSONObject("clip").getBoolean("enabled"))
        assertTrue(o.getJSONObject("clip").getBoolean("auto_write"))
        // 全关是缺省，不写出
        assertFalse(JSONObject(f.copy(clip = SyncModel.Clip()).toSettingsJson()).has("clip"))
        // 提示方式、单张上限是缺省值时不写出
        val c = o.getJSONObject("clip")
        assertFalse(c.has("notify"))
        assertFalse(c.has("image_max_mb"))
    }

    @Test
    fun notifyAndImageLimitRoundTripAndClamp() {
        val f = SyncModel.parseForm("""{"settings":{"clip":{"enabled":true,"notify":"off","image_max_mb":30}}}""")
        assertEquals(SyncModel.ClipNotify.OFF, f.clip.notify)
        assertEquals(30, f.clip.imageMaxMb)
        val c = JSONObject(f.copy(intervalMin = 30).toSettingsJson()).getJSONObject("clip")
        assertEquals("off", c.getString("notify"))
        assertEquals(30, c.getInt("image_max_mb"))
        val b = SyncModel.parseForm("""{"settings":{"clip":{"notify":"brief"}}}""")
        assertEquals(SyncModel.ClipNotify.BRIEF, b.clip.notify)
        assertEquals("brief", JSONObject(b.toSettingsJson()).getJSONObject("clip").getString("notify"))
        val odd = SyncModel.parseForm("""{"settings":{"clip":{"notify":"loud","image_max_mb":999}}}""")
        assertEquals(SyncModel.ClipNotify.FULL, odd.clip.notify)
        assertEquals(50, odd.clip.imageMaxMb)
        assertEquals(1, SyncModel.parseForm("""{"settings":{"clip":{"image_max_mb":0}}}""").clip.imageMaxMb)
        assertEquals(50, SyncModel.parseForm("""{"settings":{"clip":{"image_max_mb":"x"}}}""").clip.imageMaxMb)
        // 只改了提示方式（开关全关）也要写出
        assertTrue(JSONObject(SyncModel.Form(clip = SyncModel.Clip(notify = SyncModel.ClipNotify.BRIEF)).toSettingsJson()).has("clip"))
    }

    /** 互传的两个上限手机上没有设置项：读进来要原样写回，缺省不写出，越界夹到 1..2048 */
    @Test
    fun transferLimitsSurviveWritesAndClamp() {
        val f = SyncModel.parseForm("""{"settings":{"clip":{"enabled":true,"auto_accept_mb":5,"file_max_mb":100}}}""")
        assertEquals(5, f.clip.autoAcceptMb)
        assertEquals(100, f.clip.fileMaxMb)
        val c = JSONObject(f.copy(clip = f.clip.copy(autoWrite = true)).toSettingsJson()).getJSONObject("clip")
        assertEquals(5, c.getInt("auto_accept_mb"))
        assertEquals(100, c.getInt("file_max_mb"))
        val d = JSONObject(SyncModel.Form(clip = SyncModel.Clip(enabled = true)).toSettingsJson()).getJSONObject("clip")
        assertFalse(d.has("auto_accept_mb"))
        assertFalse(d.has("file_max_mb"))
        val odd = SyncModel.parseForm("""{"settings":{"clip":{"auto_accept_mb":0,"file_max_mb":99999}}}""").clip
        assertEquals(1, odd.autoAcceptMb)
        assertEquals(2048, odd.fileMaxMb)
        assertEquals(20, SyncModel.parseForm("""{"settings":{"clip":{"auto_accept_mb":"x"}}}""").clip.autoAcceptMb)
    }

    @Test
    fun optionStepsCarryNotifyAndImageLimit() {
        val saved = webdav.copy(clip = SyncModel.Clip(enabled = true, notify = SyncModel.ClipNotify.BRIEF, imageMaxMb = 8))
        val step = ClipSyncModel.optionSteps(saved, saved.clip.copy(autoWrite = true)).single() as Step.SetSettings
        val c = JSONObject(step.json).getJSONObject("clip")
        assertEquals("brief", c.getString("notify"))
        assertEquals(8, c.getInt("image_max_mb"))
        assertTrue(c.getBoolean("auto_write"))
    }

    @Test
    fun imageMaxClampsAndSkipsUnchanged() {
        val saved = SyncModel.Clip(enabled = true)
        assertEquals(30, ClipSyncModel.imageMaxChange(saved, "30")?.imageMaxMb)
        assertNull("手机封顶 50，等于已保存值", ClipSyncModel.imageMaxChange(saved, "500"))
        assertEquals(1, ClipSyncModel.imageMaxChange(saved, "0")?.imageMaxMb)
        assertEquals(12, ClipSyncModel.imageMaxChange(saved, " 12 ")?.imageMaxMb)
        assertNull("没变不写", ClipSyncModel.imageMaxChange(saved, "50"))
        assertNull("不是数字不写", ClipSyncModel.imageMaxChange(saved, ""))
        assertNull(ClipSyncModel.imageMaxChange(saved, "x"))
        assertTrue("其余字段原样", ClipSyncModel.imageMaxChange(saved.copy(autoWrite = true), "8")!!.autoWrite)
        assertFalse(ClipSyncModel.IMAGE_MAX_HINT.contains("帧"))
        assertTrue(ClipSyncModel.IMAGE_MAX_HINT.contains("大图"))
    }

    @Test
    fun notifyChangeOnlyWhenDifferent() {
        val saved = SyncModel.Clip(enabled = true, autoWrite = true)
        val brief = ClipSyncModel.notifyChange(saved, SyncModel.ClipNotify.BRIEF)!!
        assertEquals(SyncModel.ClipNotify.BRIEF, brief.notify)
        assertTrue("其余字段原样", brief.enabled && brief.autoWrite && brief.imageMaxMb == saved.imageMaxMb)
        assertNull(ClipSyncModel.notifyChange(saved, SyncModel.ClipNotify.FULL))
    }

    @Test
    fun textAndFilesDefaultOnAndOnlyWrittenWhenOff() {
        val old = SyncModel.parseForm("""{"settings":{"clip":{"enabled":true}}}""").clip
        assertTrue(old.text && old.files)
        assertTrue(SyncModel.parseForm("""{"settings":{}}""").clip.let { it.text && it.files })
        val on = JSONObject(SyncModel.Form(clip = SyncModel.Clip(enabled = true)).toSettingsJson()).getJSONObject("clip")
        assertFalse(on.has("text"))
        assertFalse(on.has("files"))
        val off = SyncModel.Clip(enabled = true, text = false, files = false)
        val j = JSONObject(SyncModel.Form(clip = off).toSettingsJson()).getJSONObject("clip")
        assertFalse(j.getBoolean("text"))
        assertFalse(j.getBoolean("files"))
        val back = SyncModel.parseForm(SyncModel.Form(clip = off).let { """{"settings":${it.toSettingsJson()}}""" }).clip
        assertFalse(back.text)
        assertFalse(back.files)
    }

    @Test
    fun optionStepsKeepOtherFieldsWhenTogglingSubSwitch() {
        val saved = webdav.copy(clip = SyncModel.Clip(enabled = true, autoWrite = true, imageMaxMb = 8))
        val step = ClipSyncModel.optionSteps(saved, saved.clip.copy(files = false)).single() as Step.SetSettings
        val c = JSONObject(step.json).getJSONObject("clip")
        assertFalse(c.getBoolean("files"))
        assertFalse(c.has("text"))
        assertTrue(c.getBoolean("enabled") && c.getBoolean("auto_write"))
        assertEquals(8, c.getInt("image_max_mb"))
    }

    @Test
    fun subSwitchesSkipWhenBusyOrUnchanged() {
        val c = SyncModel.Clip(enabled = true)
        assertNull("忙不写", ClipSyncModel.textToggle(c, busy = true, on = false))
        assertNull("没变不写", ClipSyncModel.textToggle(c, busy = false, on = true))
        assertEquals(false, ClipSyncModel.textToggle(c, busy = false, on = false)?.text)
        assertNull("忙不写", ClipSyncModel.filesToggle(c, busy = true, on = false))
        assertNull("没变不写", ClipSyncModel.filesToggle(c, busy = false, on = true))
        val f = ClipSyncModel.filesToggle(c, busy = false, on = false)!!
        assertEquals(false, f.files)
        assertTrue("另一项不动", f.text && f.enabled)
    }

    @Test
    fun textsNoLongerCallSubFeatureByMasterName() {
        assertEquals("设备互联", ClipSyncModel.HUB_TITLE)
        assertEquals("同步剪贴板", ClipSyncModel.TEXT_TITLE)
        assertFalse("同步剪贴板" in ClipSyncModel.SHARED_KEY_NOTE)
        assertTrue("设备互联" in ClipSyncModel.SHARED_KEY_NOTE)
        assertFalse("同步剪贴板" in ClipSyncModel.JOINED_TEXT)
        assertFalse("高级选项" in ClipSyncModel.IMAGES_INFO)
        assertTrue("更多选项" in ClipSyncModel.IMAGES_INFO)
        assertTrue("设备互联" in ClipSyncModel.INTRO_CONFIRM)
    }

    /** 副标题一行内（约 20 字）；长话进 ⓘ */
    @Test
    fun summariesAreShort() {
        val summaries = listOf(
            ClipSyncModel.HUB_DESC, ClipSyncModel.TEXT_DESC, ClipSyncModel.FILES_DESC, ClipSyncModel.AUTO_WRITE_DESC,
            ClipSyncModel.IMAGES_DESC, ClipSyncModel.ADVANCED_DESC, ClipSyncModel.PAIR_DESC, ClipSyncModel.JOIN_LOCKED_SHORT,
        )
        for (t in summaries) assertTrue("$t", t.length <= 20)
    }

    @Test
    fun statusLineIsOneShortLine() {
        assertEquals("已启用 · 仅局域网", ClipSyncModel.statusLine(true))
        assertFalse(ClipSyncModel.statusLine(true).contains('\n'))
        assertTrue(ClipSyncModel.INTRO.contains("自动写入") && ClipSyncModel.INTRO.contains("剪贴板面板"))
    }

    @Test
    fun statusParsesHasKeySeparatelyFromJoined() {
        val s = SyncModel.parseStatus("""{"joined":false,"has_key":true}""")
        assertTrue(s.hasKey)
        assertFalse(s.joined)
    }

    @Test
    fun turningOnAsksFirstTurningOffWritesDirectly() {
        val off = SyncModel.Form()
        val on = off.copy(clip = SyncModel.Clip(enabled = true))
        assertEquals(SwitchAct.CONFIRM, ClipSyncModel.switchRequest(off, true))
        assertEquals(SwitchAct.SEND, ClipSyncModel.switchRequest(on, false))
        assertEquals(SwitchAct.NOTHING, ClipSyncModel.switchRequest(on, true))
    }

    @Test
    fun enablingWritesSettingsThenCreatesALocalKeyOnlyWithoutOne() {
        val steps = ClipSyncModel.enableSteps(SyncModel.Form(), hasKey = false)
        assertEquals(2, steps.size)
        val set = steps[0] as Step.SetSettings
        assertTrue(JSONObject(set.json).getJSONObject("clip").getBoolean("enabled"))
        assertEquals(Step.Command("create_key_local"), steps[1])
        assertEquals(1, ClipSyncModel.enableSteps(SyncModel.Form(), hasKey = true).size)
    }

    @Test
    fun enablingKeepsStorageSettings() {
        val set = ClipSyncModel.enableSteps(webdav, hasKey = true).single() as Step.SetSettings
        val o = JSONObject(set.json)
        assertEquals("webdav", o.getJSONObject("backend").getString("type"))
        assertTrue(o.getBoolean("enabled"))
    }

    @Test
    fun peersAndWindowParse() {
        val p = ClipSyncModel.parsePeers(
            """{"peers":[{"dev":"desk"}],"pairing":[{"dev":"pc2"}],"window":{"state":"open","attempts_left":2,"expires_in":281}}""",
        )
        assertEquals(listOf(ClipSyncModel.Peer("desk")), p.peers)
        assertEquals(listOf("pc2"), p.pairing)
        assertEquals(WinState.OPEN, p.window!!.state)
        assertEquals(2, p.window!!.attemptsLeft)
        assertEquals("4:41", ClipSyncModel.countdown(p.window!!.expiresIn))
        assertNull(ClipSyncModel.parsePeers("""{"peers":[],"pairing":[],"window":null}""").window)
        assertEquals(WinState.CLOSED, ClipSyncModel.parsePeers("""{"window":{"state":"weird"}}""").window!!.state)
    }

    @Test
    fun peerFlagsParseWithDefaults() {
        val p = ClipSyncModel.parsePeers(
            """{"peers":[{"dev":"old"},{"dev":"nf","text":true,"files":false,"compat":true},""" +
                """{"dev":"up","text":false,"files":false,"compat":false}]}""",
        )
        assertEquals(ClipSyncModel.Peer("old", text = true, files = true, compat = true), p.peers[0])
        assertEquals(PeerState.State.OK, p.peers[0].state)
        assertEquals(PeerState.State.NO_FILES, p.peers[1].state)
        assertFalse(p.peers[2].text)
        assertEquals(PeerState.State.NEED_UPGRADE, p.peers[2].state)
    }

    @Test
    fun hostDialogNotesAndEndToasts() {
        assertEquals("", ClipSyncModel.attemptsNote(3))
        assertEquals("刚才有人输错了配对码，还剩 1 次机会", ClipSyncModel.attemptsNote(1))
        assertEquals("已添加设备", ClipSyncModel.endToast(WinState.PAIRED))
        assertNull(ClipSyncModel.endToast(WinState.CLOSED))
        assertEquals("482 916", ClipSyncModel.spaced("482916"))
    }

    @Test
    fun joinPlanChecksPeerCodeAndKeyState() {
        val free = KeyState.FREE
        assertTrue(ClipSyncModel.joinPlan(free, null, "123456") is JoinPlan.Reject)
        assertTrue(ClipSyncModel.joinPlan(free, "pc", "12345") is JoinPlan.Reject)
        assertEquals(JoinPlan.Send, ClipSyncModel.joinPlan(free, "pc", " 123456 "))
        // 三态：无密钥 / A 直接发，B 先确认，C 拒绝（按钮本该已灰掉）
        assertEquals(JoinPlan.Send, ClipSyncModel.joinPlan(KeyState.NONE, "pc", "123456"))
        assertEquals("A 不问", JoinPlan.Send, ClipSyncModel.joinPlan(KeyState.FREE, "pc", "123456"))
        assertEquals("B 先确认", JoinPlan.Confirm, ClipSyncModel.joinPlan(KeyState.CIRCLE, "pc", "123456"))
        assertEquals(
            JoinPlan.Reject(ClipSyncModel.JOIN_LOCKED_REASON),
            ClipSyncModel.joinPlan(KeyState.LOCKED, "pc", "123456"),
        )
        assertEquals("加入后本机会离开当前互通圈，与原来圈里的设备不再互通。", ClipSyncModel.REPLACE_WARN)
        val step = ClipSyncModel.joinStep("pc", " 123456 ") as Step.Command
        assertEquals("pair_join", step.op)
        assertEquals("123456", JSONObject(step.args).getString("code"))
        assertEquals("pc", JSONObject(step.args).getString("peer"))
    }

    @Test
    fun joinErrorsMapToActionableText() {
        assertEquals(JoinFail.WRONG_CODE, ClipSyncModel.joinError("配对码不对，或对方的配对窗口已关闭").first)
        assertEquals(JoinFail.CLOSED, ClipSyncModel.joinError("连接配对设备失败: refused").first)
        assertEquals(JoinFail.NOT_FOUND, ClipSyncModel.joinError("没找到该设备，请确认对方已打开配对窗口").first)
        val (k, t) = ClipSyncModel.joinError("这台设备的文件同步正在使用另一把同步密钥，不能被配对码换掉。")
        assertEquals(JoinFail.FILES_ON, k)
        assertTrue(t, "配置文本" in t && "存储设置" in t)
        // 先给导入配置文本，其次关闭文件同步；不提重置
        assertTrue(t, t.indexOf("关闭文件同步") > t.indexOf("配置文本") && "重置同步" !in t)
        assertEquals("加入失败：x", ClipSyncModel.joinError("x").second)
    }

    /** 只在 C 态不能加入别的设备，此时配对行说明换成原因与办法 */
    @Test
    fun canJoinPerState() {
        for (s in KeyState.entries) {
            assertEquals("$s", s != KeyState.LOCKED, ClipSyncModel.canJoin(s))
            assertEquals("$s", s == KeyState.LOCKED, ClipSyncModel.pairDesc(s) == ClipSyncModel.JOIN_LOCKED_SHORT)
            assertEquals("$s", s == KeyState.LOCKED, ClipSyncModel.pairInfo(s) != null)
        }
        val why = ClipSyncModel.JOIN_LOCKED_REASON
        assertTrue("原因之外要给办法", "同步密钥" in why && "关闭本机的文件同步" in why)
        assertFalse("一行", '\n' in why)
    }

    /** 说明行只在 C 出（手机设置页看不到附近设备），且不替换按钮 */
    @Test
    fun pairNoteOnlyWhenLocked() {
        for (s in KeyState.entries) {
            assertEquals("$s", if (s == KeyState.LOCKED) ClipSyncModel.SHARED_KEY_NOTE else "", ClipSyncModel.pairNote(s))
        }
        assertEquals(
            "已通过文件同步共用同一把密钥，同一局域网内的设备开启「设备互联」后会自动互通。",
            ClipSyncModel.SHARED_KEY_NOTE,
        )
    }

    @Test
    fun circleLabelAndStatusParse() {
        assertEquals("互通圈 ab12cd", ClipSyncModel.circleLabel("ab12cd"))
        assertEquals("", ClipSyncModel.circleLabel(""))
        val s = SyncModel.parseStatus("""{"has_key":true,"key_state":"circle","circle":"ab12cd"}""")
        assertEquals(KeyState.CIRCLE, s.keyState)
        assertEquals("ab12cd", s.circle)
        assertEquals(KeyState.LOCKED, SyncModel.parseStatus("""{"key_state":"locked"}""").keyState)
        assertEquals(KeyState.FREE, SyncModel.parseStatus("""{"key_state":"free"}""").keyState)
        assertEquals(KeyState.NONE, SyncModel.parseStatus("""{}""").keyState)
        // 旧原生库不报 key_state：有密钥就按「在圈里」处理，加入前宁可多确认一次
        assertEquals(KeyState.CIRCLE, SyncModel.parseStatus("""{"has_key":true}""").keyState)
        assertEquals(KeyState.CIRCLE, SyncModel.parseStatus("""{"has_key":true,"key_state":""}""").keyState)
        assertEquals(KeyState.NONE, SyncModel.parseStatus("""{"has_key":false}""").keyState)
        assertEquals(KeyState.FREE, SyncModel.parseStatus("""{"has_key":true,"key_state":"free"}""").keyState)
        assertFalse("圈号不进状态行", "互通圈" in ClipSyncModel.statusLine(true))
        assertTrue("同步密钥" in ClipSyncModel.HOST_NO_CREDENTIALS && "存储" in ClipSyncModel.HOST_NO_CREDENTIALS)
    }

    /** 加入回执：已是同一把密钥时说无需配对，否则照旧 */
    @Test
    fun joinedTextHandlesAlreadyShared() {
        assertEquals(ClipSyncModel.ALREADY_SHARED_TEXT, ClipSyncModel.joinedText("""{"ok":true,"already_shared":true}"""))
        assertTrue(ClipSyncModel.joinedText("""{"ok":true}""").startsWith("已加入"))
        assertTrue(ClipSyncModel.joinedText(null).startsWith("已加入"))
    }

    @Test
    fun thirdWrongCodeSaysDiscarded() {
        var bad = Bad()
        val (t1, b1) = ClipSyncModel.afterJoinFailure("配对码不对", "pc", bad)
        assertTrue(t1.endsWith("还可再试 2 次，之后码会作废。"))
        bad = b1
        val (t2, b2) = ClipSyncModel.afterJoinFailure("配对码不对", "pc", bad)
        assertTrue(t2.endsWith("还可再试 1 次，之后码会作废。"))
        val (t3, b3) = ClipSyncModel.afterJoinFailure("配对码不对", "pc", b2)
        assertEquals(ClipSyncModel.EXHAUSTED_TEXT, t3)
        assertEquals(Bad(), b3)
        // 换了设备重新计数
        assertEquals(1, ClipSyncModel.afterJoinFailure("配对码不对", "other", b2).second.count)
    }

    @Test
    fun deviceVanishingAfterAWrongCodeMeansClosed() {
        assertTrue(ClipSyncModel.vanished(Bad("pc", 1), listOf("x")))
        assertFalse(ClipSyncModel.vanished(Bad("pc", 1), listOf("pc")))
        assertFalse(ClipSyncModel.vanished(Bad(), emptyList()))
    }

    @Test
    fun receivedToastNamesDeviceWithoutContent() {
        val full = SyncModel.ClipNotify.FULL
        assertEquals("收到来自 desk 的剪贴板，可在剪贴板面板取用", ClipSyncModel.receivedToast("desk", full, false))
        assertEquals("收到来自 其他设备 的剪贴板，可在剪贴板面板取用", ClipSyncModel.receivedToast("", full, false))
    }

    /** 提示方式 × 自动写入 × 文字 / 图片 */
    @Test
    fun receivedToastMatrix() {
        val (full, brief, off) = Triple(SyncModel.ClipNotify.FULL, SyncModel.ClipNotify.BRIEF, SyncModel.ClipNotify.OFF)
        assertEquals("收到来自 desk 的剪贴板，已写入剪贴板，可直接粘贴", ClipSyncModel.receivedToast("desk", full, true))
        for (w in listOf(false, true)) {
            assertEquals("收到来自 desk 的剪贴板", ClipSyncModel.receivedToast("desk", brief, w))
            assertNull(ClipSyncModel.receivedToast("desk", off, w))
        }
        val img = com.windinput.ime.core.ClipImages
        assertEquals("收到来自 desk 的图片，可在剪贴板面板取用", img.receivedToast("desk", full))
        assertEquals("收到来自 desk 的图片", img.receivedToast("desk", brief))
        assertNull(img.receivedToast("desk", off))
    }

    /** 键盘内提示行的短文案 */
    @Test
    fun receivedLineIsShort() {
        val (full, brief) = SyncModel.ClipNotify.FULL to SyncModel.ClipNotify.BRIEF
        fun line(n: SyncModel.ClipNotify, auto: Boolean, suggested: Boolean, count: Int = 1, from: String = "desk") =
            ClipSyncModel.receivedLine(from, n, auto, suggested, count)
        assertEquals("收到剪贴板 · desk · 可直接粘贴", line(full, auto = true, suggested = true))
        assertEquals("收到剪贴板 · desk", line(full, auto = false, suggested = true))
        assertEquals("收到剪贴板 · 其他设备 · 在剪贴板面板", line(full, auto = false, suggested = false, from = ""))
        assertEquals("收到 3 条剪贴板 · desk · 在剪贴板面板", line(full, auto = false, suggested = true, count = 3))
        assertEquals("收到剪贴板 · desk", line(brief, auto = true, suggested = false))
        val img = com.windinput.ime.core.ClipImages
        assertEquals("收到图片 · desk · 在剪贴板面板", img.receivedLine("desk", full, 1))
        assertEquals("收到 2 张图片 · desk", img.receivedLine("desk", brief, 2))
    }

    // ── 设备配对页 ──

    @Test
    fun pairActsFollowRoute() {
        val toPair = ClipSyncModel.pairActs(null, SyncFlow.PAIR)
        assertEquals(ClipSyncModel.PairActs(openHost = false, closeHost = false, search = true), toPair)
        // 进添加设备：开窗、查找暂停
        assertEquals(ClipSyncModel.PairActs(openHost = true, closeHost = false, search = false), ClipSyncModel.pairActs(SyncFlow.PAIR, SyncFlow.PAIR_HOST))
        // 返回配对页：关窗、恢复查找
        assertEquals(ClipSyncModel.PairActs(openHost = false, closeHost = true, search = true), ClipSyncModel.pairActs(SyncFlow.PAIR_HOST, SyncFlow.PAIR))
        // 离开同步页或回主页面：都停
        assertEquals(ClipSyncModel.PairActs(openHost = false, closeHost = true, search = false), ClipSyncModel.pairActs(SyncFlow.PAIR_HOST, null))
        assertEquals(ClipSyncModel.PairActs(openHost = false, closeHost = false, search = false), ClipSyncModel.pairActs(SyncFlow.PAIR, null))
        // 同一页重报不重开窗
        assertFalse(ClipSyncModel.pairActs(SyncFlow.PAIR_HOST, SyncFlow.PAIR_HOST).openHost)
        assertFalse(ClipSyncModel.pairActs(SyncFlow.GROUP, SyncFlow.KEY_VIEW).search)
    }

    @Test
    fun nearbyViewPriority() {
        assertEquals(ClipSyncModel.NearbyView.LOCKED, ClipSyncModel.nearbyView(KeyState.LOCKED, noLan = true, found = 3))
        assertEquals(ClipSyncModel.NearbyView.NO_LAN, ClipSyncModel.nearbyView(KeyState.FREE, noLan = true, found = 3))
        assertEquals(ClipSyncModel.NearbyView.EMPTY, ClipSyncModel.nearbyView(KeyState.CIRCLE, noLan = false, found = 0))
        assertEquals(ClipSyncModel.NearbyView.LIST, ClipSyncModel.nearbyView(KeyState.NONE, noLan = false, found = 1))
    }

    @Test
    fun pairPageTextsAreShort() {
        for (t in listOf(ClipSyncModel.PAIR_LEAD, ClipSyncModel.ADD_DEVICE_DESC, ClipSyncModel.NEARBY_EMPTY, ClipSyncModel.TRANSFER_DESC, ClipSyncModel.FILES_NOTIFY_OFF_DESC)) {
            assertTrue(t, t.length <= 20)
        }
        assertTrue(ClipSyncModel.PAIR_LEAD_INFO.length <= 100)
        assertEquals("添加设备", SyncFlow.PAIR_HOST.title)
        assertTrue("对方页里的入口名", "添加设备" in ClipSyncModel.NEARBY_EMPTY)
    }
}
