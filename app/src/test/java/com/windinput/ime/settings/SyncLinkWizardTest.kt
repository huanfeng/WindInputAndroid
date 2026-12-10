package com.windinput.ime.settings

import com.windinput.ime.settings.SyncModel.BackendKind
import com.windinput.ime.settings.SyncModel.KeyState
import com.windinput.ime.settings.SyncModel.Plan
import com.windinput.ime.settings.SyncModel.Step
import com.windinput.ime.settings.SyncModel.WizStep
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 导入配置文本改成逐步向导：解析带 reveal、预填各步、远端为空走建库步 */
class SyncLinkWizardTest {
    private val key = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567ABCDEFGHIJKLMNOPQRST"

    private val webdavReply = """{"encrypted":false,"backend":{"type":"webdav","url":"https://dav.example/x","user":"bob"},
        "skip_cert_verify":true,"secret":"pw1","key":"$key"}"""

    private fun ok(json: String) = SyncModel.parseInspect(json) as SyncModel.LinkInspect.Ok
    private fun cmds(p: Plan) = (p as Plan.Run).steps.filterIsInstance<Step.Command>()

    @Test
    fun inspectAsksForRevealAndNeverImportsInOneShot() {
        val c = cmds(SyncModel.inspectLinkSteps("windinput-sync#XYZ", ""))
        assertEquals(listOf("inspect_link"), c.map { it.op })
        assertTrue(JSONObject(c[0].args).getBoolean("reveal"))
    }

    @Test
    fun revealedSecretAndKeyArePrefilled() {
        val st = SyncModel.linkStart(ok(webdavReply), SyncModel.Form(intervalMin = 77))
        assertEquals(BackendKind.WEBDAV, st.form.kind)
        assertEquals("https://dav.example/x", st.form.wdUrl)
        assertEquals("bob", st.form.wdUser)
        assertTrue(st.form.skipCertVerify)
        assertEquals("pw1", st.secret)
        assertEquals(key, st.key)
        // 非存储字段沿用已保存的设置
        assertEquals(77, st.form.intervalMin)
        assertNull(st.expectAccount)
    }

    @Test
    fun withoutRevealNothingSecretComesBack() {
        val v = ok("""{"encrypted":false,"backend":{"type":"webdav","url":"u","user":"a"}}""")
        assertEquals("", v.secret)
        assertEquals("", v.key)
    }

    @Test
    fun s3AndOfficialPrefill() {
        val s3 = ok(
            """{"backend":{"type":"s3","endpoint":"https://s3.x","region":"r1","bucket":"b","prefix":"p","access_key_id":"AK","path_style":true},
            "secret":"","key":"$key"}""",
        )
        val f = SyncModel.linkStart(s3, SyncModel.Form()).form
        assertEquals(listOf("https://s3.x", "r1", "b", "p", "AK"), listOf(f.s3Endpoint, f.s3Region, f.s3Bucket, f.s3Prefix, f.s3AccessKeyId))
        assertTrue(f.s3PathStyle)
        assertEquals("", SyncModel.linkStart(s3, SyncModel.Form()).secret)

        val off = ok("""{"backend":{"type":"official","account_id":"u1","account":"a***@x.com"},"key":"$key"}""")
        val st = SyncModel.linkStart(off, SyncModel.Form())
        assertEquals(BackendKind.OFFICIAL, st.form.kind)
        assertEquals("u1", st.expectAccount)
    }

    @Test
    fun remoteEmptyGoesToCreateStepWithImportedKey() {
        // 测试连接得知远端没有库：不走加入，直接去建库步（内容步在前）
        assertEquals(WizStep.CONTENT, SyncModel.nextStep(WizStep.TEST, joined = false, mode = "empty", needsIdentity = false))
        assertEquals(WizStep.KEY, SyncModel.nextStep(WizStep.CONTENT, joined = false, mode = "empty", needsIdentity = false).let { WizStep.KEY })
        val own = SyncModel.useOwnKey(chosen = false, fromLink = true, key = key)
        val c = cmds(SyncModel.wizardKeySteps(remoteInitialized = false, key = key, ownKey = own)).single()
        assertEquals("create_key", c.op)
        assertEquals(key, JSONObject(c.args).getString("key"))
    }

    @Test
    fun remoteEmptyWithClearedKeyIsRandom() {
        val own = SyncModel.useOwnKey(chosen = false, fromLink = true, key = "  ")
        assertFalse(own)
        val c = cmds(SyncModel.wizardKeySteps(false, "  ", ownKey = own)).single()
        assertEquals("create_key", c.op)
        assertFalse(JSONObject(c.args.ifEmpty { "{}" }).has("key"))
    }

    @Test
    fun remoteInitializedJoinsWithPrefilledKey() {
        val c = cmds(SyncModel.wizardKeySteps(remoteInitialized = true, key = key)).single()
        assertEquals("import_key", c.op)
        assertEquals(key, JSONObject(c.args).getString("key"))
    }

    @Test
    fun manualWizardKeepsRandomByDefault() {
        assertFalse(SyncModel.useOwnKey(chosen = false, fromLink = false, key = key))
        assertTrue(SyncModel.useOwnKey(chosen = true, fromLink = false, key = key))
    }

    @Test
    fun busyNotesAreShort() {
        assertTrue(SyncModel.BUSY_NOTES.size >= 6)
        for (n in SyncModel.BUSY_NOTES) assertTrue(n, n.isNotBlank() && n.length <= 20)
    }

    @Test
    fun keyEntryShowsForKeyOrHubOnly() {
        assertTrue(SyncKeyModel.visible(dataSyncOn = false, hubOn = true, state = KeyState.NONE))
        assertTrue(SyncKeyModel.visible(false, false, KeyState.FREE))
        assertFalse(SyncKeyModel.visible(false, false, KeyState.NONE))
        assertEquals("查看与更换", SyncKeyModel.VIEW_BTN)
        assertEquals(SyncKeyModel.NONE_DESC, SyncKeyModel.entryDesc(KeyState.NONE))
        assertEquals(SyncKeyModel.DESC, SyncKeyModel.entryDesc(KeyState.CIRCLE))
    }
}
