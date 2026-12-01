package com.windinput.ime.settings

import com.windinput.ime.settings.ClipSyncModel.Bad
import com.windinput.ime.settings.ClipSyncModel.JoinFail
import com.windinput.ime.settings.ClipSyncModel.JoinPlan
import com.windinput.ime.settings.ClipSyncModel.SwitchAct
import com.windinput.ime.settings.ClipSyncModel.WinState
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
    fun advancedDialogClampsAndSkipsUnchanged() {
        val saved = SyncModel.Clip(enabled = true)
        assertEquals(30, ClipSyncModel.advancedClip(saved, "30")?.imageMaxMb)
        assertNull("手机封顶 50，等于已保存值", ClipSyncModel.advancedClip(saved, "500"))
        assertEquals(1, ClipSyncModel.advancedClip(saved, "0")?.imageMaxMb)
        assertEquals(12, ClipSyncModel.advancedClip(saved, " 12 ")?.imageMaxMb)
        assertNull("没变不写", ClipSyncModel.advancedClip(saved, "50"))
        assertNull("不是数字只关框", ClipSyncModel.advancedClip(saved, ""))
        assertFalse(ClipSyncModel.IMAGE_MAX_HINT.contains("帧"))
        assertTrue(ClipSyncModel.IMAGE_MAX_HINT.contains("大图"))
    }

    @Test
    fun statusLineIsOneShortLine() {
        assertEquals("已启用 · 仅局域网", ClipSyncModel.statusLine(true))
        assertFalse(ClipSyncModel.statusLine(true).contains('\n'))
        assertTrue(ClipSyncModel.INTRO.contains("自动写入") && ClipSyncModel.INTRO.contains("接收提示"))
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
        assertEquals(listOf("desk"), p.peers)
        assertEquals(listOf("pc2"), p.pairing)
        assertEquals(WinState.OPEN, p.window!!.state)
        assertEquals(2, p.window!!.attemptsLeft)
        assertEquals("4:41", ClipSyncModel.countdown(p.window!!.expiresIn))
        assertNull(ClipSyncModel.parsePeers("""{"peers":[],"pairing":[],"window":null}""").window)
        assertEquals(WinState.CLOSED, ClipSyncModel.parsePeers("""{"window":{"state":"weird"}}""").window!!.state)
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
    fun joinPlanChecksPeerCodeFilesAndKey() {
        val f = SyncModel.Form()
        assertTrue(ClipSyncModel.joinPlan(f, false, null, "123456") is JoinPlan.Reject)
        assertTrue(ClipSyncModel.joinPlan(f, false, "pc", "12345") is JoinPlan.Reject)
        // 文件同步开着时密钥不会被换掉（核心判：同一把回「无需配对」，不同的拒绝），不弹替换确认
        assertEquals(JoinPlan.Send, ClipSyncModel.joinPlan(webdav, true, "pc", "123456"))
        assertEquals(JoinPlan.Confirm, ClipSyncModel.joinPlan(f, true, "pc", "123456"))
        assertEquals(JoinPlan.Send, ClipSyncModel.joinPlan(f, false, "pc", " 123456 "))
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
        assertTrue(t, "配置文本" in t && "存储设置" in t && "或在本机重置同步" in t)
        assertEquals("加入失败：x", ClipSyncModel.joinError("x").second)
    }

    /** 已有密钥且已加入文件同步：配对按钮换成「无需配对」说明；任一条件不满足照常给按钮 */
    @Test
    fun sharedKeyReplacesPairingButtons() {
        assertTrue(ClipSyncModel.keySharedByFiles(webdav, hasKey = true, joined = true))
        assertFalse(ClipSyncModel.keySharedByFiles(webdav, hasKey = false, joined = true))
        assertFalse(ClipSyncModel.keySharedByFiles(webdav, hasKey = true, joined = false))
        assertFalse(ClipSyncModel.keySharedByFiles(SyncModel.Form(), hasKey = true, joined = true))
        assertTrue("无需配对" in ClipSyncModel.SHARED_KEY_NOTE)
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
}
