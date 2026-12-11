package com.windinput.ime.settings

import com.windinput.ime.settings.SyncKeyModel.Check
import com.windinput.ime.settings.SyncKeyModel.Fail
import com.windinput.ime.settings.SyncKeyModel.SpecifyPlan
import com.windinput.ime.settings.SyncModel.KeyState
import com.windinput.ime.settings.SyncModel.Plan
import com.windinput.ime.settings.SyncModel.Step
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncKeyModelTest {
    private val raw = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567ABCDEFGHIJKLMNOPQRST"
    private val grouped = raw.chunked(4).joinToString("-")

    @Test
    fun rawKeyIs52Chars() = assertEquals(52, raw.length)

    @Test
    fun precheckTolleratesSpacesHyphensAndCase() {
        assertEquals(Check.Ok(raw), SyncKeyModel.precheck(grouped))
        assertEquals(Check.Ok(raw), SyncKeyModel.precheck("  ${raw.lowercase()}\n"))
        assertEquals(Check.Ok(raw), SyncKeyModel.precheck(raw.chunked(13).joinToString(" ")))
    }

    @Test
    fun precheckRejectsBadInput() {
        assertTrue(SyncKeyModel.precheck("") is Check.Bad)
        assertTrue(SyncKeyModel.precheck("   ") is Check.Bad)
        val short = SyncKeyModel.precheck(raw.dropLast(1)) as Check.Bad
        assertTrue(short.reason, SyncKeyModel.FRAG_LEN in short.reason)
        val bad = SyncKeyModel.precheck(raw.dropLast(1) + "1") as Check.Bad
        assertTrue(bad.reason, SyncKeyModel.FRAG_CHARS in bad.reason)
    }

    @Test
    fun visibleWhenAnyOnOrHasKey() {
        assertFalse(SyncKeyModel.visible(false, false, KeyState.NONE))
        assertTrue(SyncKeyModel.visible(true, false, KeyState.NONE))
        assertTrue(SyncKeyModel.visible(false, true, KeyState.NONE))
        for (s in KeyState.entries - KeyState.NONE) assertTrue("$s", SyncKeyModel.visible(false, false, s))
    }

    @Test
    fun actionsPerState() {
        val none = SyncKeyModel.actions(KeyState.NONE)
        assertTrue(none.generate && none.specify && !none.reveal && !none.copy && !none.specifyViaReset)
        for (s in listOf(KeyState.FREE, KeyState.CIRCLE)) {
            val a = SyncKeyModel.actions(s)
            assertTrue("$s", a.reveal && a.copy && a.specify && !a.generate && !a.specifyViaReset)
        }
        val locked = SyncKeyModel.actions(KeyState.LOCKED)
        assertTrue(locked.reveal && locked.copy && locked.specifyViaReset)
        assertFalse("locked 不直接指定", locked.specify)
    }

    @Test
    fun lockedNeverCallsSetKeyDirectly() {
        assertEquals(SpecifyPlan.ToReset(raw), SyncKeyModel.planSpecify(KeyState.LOCKED, grouped))
        assertEquals(SpecifyPlan.AskLeave(raw), SyncKeyModel.planSpecify(KeyState.CIRCLE, grouped))
        assertEquals(SpecifyPlan.Send(raw, false), SyncKeyModel.planSpecify(KeyState.FREE, grouped))
        assertEquals(SpecifyPlan.Send(raw, false), SyncKeyModel.planSpecify(KeyState.NONE, grouped))
        assertTrue(SyncKeyModel.planSpecify(KeyState.LOCKED, "x") is SpecifyPlan.Invalid)
    }

    @Test
    fun coreErrorSubstringsMapToActions() {
        assertEquals(Fail.NEED_CONFIRM, SyncKeyModel.classify("设置后本机会离开当前互联圈，请确认（confirm_leave_circle）"))
        assertEquals(Fail.LOCKED, SyncKeyModel.classify("本机已在用同步库，请到「重置远端」里使用指定密钥，或先关闭文件同步"))
        assertEquals(Fail.WEAK, SyncKeyModel.classify("这把密钥太规律，请用随机生成的"))
        assertEquals(Fail.FORMAT, SyncKeyModel.classify("同步密钥长度不对"))
        assertEquals(Fail.FORMAT, SyncKeyModel.classify("同步密钥含非法字符"))
        assertEquals(Fail.OTHER, SyncKeyModel.classify("同步线程没有响应"))
    }

    @Test
    fun argsShapes() {
        val on = JSONObject(SyncKeyModel.setKeyArgs(raw, true))
        assertEquals(raw, on.getString("key"))
        assertTrue(on.getBoolean("confirm"))
        assertFalse(JSONObject(SyncKeyModel.setKeyArgs(raw, false)).has("confirm"))
        val r = JSONObject(SyncKeyModel.resetArgs(raw))
        assertTrue(r.getBoolean("confirm") && r.getString("key") == raw)
        assertFalse("留空 = 随机", JSONObject(SyncKeyModel.resetArgs("")).has("key"))
        assertFalse(JSONObject(SyncKeyModel.resetArgs(null)).has("key"))
        assertEquals(Check.Ok(""), SyncKeyModel.resetKeyCheck("  "))
        assertTrue(SyncKeyModel.resetKeyCheck("abc") is Check.Bad)
    }

    @Test
    fun wizardOwnKeyUsesCreateKeyWithKey() {
        val own = SyncModel.wizardKeySteps(false, grouped, ownKey = true) as Plan.Run
        val c = own.steps.single() as Step.Command
        assertEquals("create_key", c.op)
        assertEquals(raw, JSONObject(c.args).getString("key"))
        assertTrue(SyncModel.wizardKeySteps(false, "x", ownKey = true) is Plan.Invalid)
        // 默认仍是随机生成，不带 key
        val rnd = (SyncModel.wizardKeySteps(false, "ignored") as Plan.Run).steps.single() as Step.Command
        assertEquals("create_key", rnd.op)
        assertFalse(JSONObject(rnd.args.ifEmpty { "{}" }).has("key"))
    }

    @Test
    fun setResultAndMask() {
        assertEquals(SyncKeyModel.SAME_TEXT, SyncKeyModel.setResultText("""{"ok":true,"same":true}"""))
        assertEquals(SyncKeyModel.SET_OK, SyncKeyModel.setResultText("""{"ok":true,"same":false}"""))
        assertEquals(SyncKeyModel.SET_OK, SyncKeyModel.setResultText(null))
        assertFalse(raw in SyncKeyModel.mask(raw))
    }

    @Test
    fun summariesAreShort() {
        assertTrue(SyncKeyModel.DESC.length <= 20)
        assertTrue(SyncKeyModel.NONE_DESC.length <= 20)
        assertTrue(SyncKeyModel.SAVE_NOTE.length <= 20)
        assertTrue(SyncKeyModel.RESET_ROW_DESC.length <= 20)
        assertNull(SyncModel.keyFromReply("{}"))
    }

    /** 没密钥：生成或用已有的；有密钥：用其他的；已锁定只能重置远端 */
    @Test
    fun changeRowsPerState() {
        assertEquals(listOf(SyncKeyModel.ChangeRow.GENERATE, SyncKeyModel.ChangeRow.SPECIFY), SyncKeyModel.changeRows(KeyState.NONE))
        assertEquals(listOf(SyncKeyModel.ChangeRow.SPECIFY), SyncKeyModel.changeRows(KeyState.FREE))
        assertEquals(listOf(SyncKeyModel.ChangeRow.SPECIFY), SyncKeyModel.changeRows(KeyState.CIRCLE))
        assertEquals(listOf(SyncKeyModel.ChangeRow.RESET), SyncKeyModel.changeRows(KeyState.LOCKED))
    }

    /** 显示时 4 位一组、空格隔开，原有连字符不论有无都一样 */
    @Test
    fun groupedKeyInFours() {
        assertEquals("ABCD EFGH IJ", SyncKeyModel.grouped("ABCD-EFGH-IJ"))
        assertEquals("ABCD EFGH IJ", SyncKeyModel.grouped("ABCDEFGHIJ"))
        val g = SyncKeyModel.grouped(raw)
        assertEquals(raw.filter { it.isLetterOrDigit() }, g.replace(" ", ""))
        assertTrue(g.split(' ').dropLast(1).all { it.length == 4 })
    }
}
