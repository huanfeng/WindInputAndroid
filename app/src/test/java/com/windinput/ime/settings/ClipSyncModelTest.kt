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
        assertEquals(JoinPlan.Reject(ClipSyncModel.FILES_ON_ADVICE), ClipSyncModel.joinPlan(webdav, true, "pc", "123456"))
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
        assertEquals(JoinFail.FILES_ON, ClipSyncModel.joinError("本机已开启文件同步，请用同步密钥或配置文本加入").first)
        assertEquals("加入失败：x", ClipSyncModel.joinError("x").second)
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
        assertEquals("收到来自 desk 的剪贴板，可在剪贴板面板取用", ClipSyncModel.receivedToast("desk"))
        assertEquals("收到来自 其他设备 的剪贴板，可在剪贴板面板取用", ClipSyncModel.receivedToast(""))
    }
}
