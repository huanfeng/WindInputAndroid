package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {
    @Test fun newerPatchAndMinor() {
        assertTrue(UpdateCheck.isNewer("0.5.3", "0.5.4"))
        assertTrue(UpdateCheck.isNewer("0.5.9", "0.6.0"))
        assertFalse(UpdateCheck.isNewer("0.5.4", "0.5.3"))
        assertFalse(UpdateCheck.isNewer("0.5.3", "0.5.3"))
    }

    @Test fun releaseBeatsItsOwnPrerelease() {
        assertTrue(UpdateCheck.isNewer("0.5.4-dev.3", "0.5.4"))
        assertFalse(UpdateCheck.isNewer("0.5.4", "0.5.4-dev.3"))
    }

    @Test fun devBuildAheadOfLatestReleaseIsNotOutdated() {
        assertFalse(UpdateCheck.isNewer("0.5.4-dev.3", "0.5.3"))
    }

    @Test fun prereleaseCompareBySuffixNumber() {
        assertTrue(UpdateCheck.isNewer("0.5.4-dev.3", "0.5.4-dev.10"))
        assertFalse(UpdateCheck.isNewer("0.5.4-dev.10", "0.5.4-dev.3"))
    }

    @Test fun unparsableMeansNoUpdate() {
        assertFalse(UpdateCheck.isNewer("0.5.3", "abc"))
        assertFalse(UpdateCheck.isNewer("", "0.5.4"))
    }

    @Test fun parseValid() {
        val l = UpdateCheck.parse(
            """{"version":"0.5.3","apkUrl":"https://dl.windinput.com/WindInputAndroid-0.5.3.apk","size":43929240,"releaseNotesUrl":"https://github.com/x"}""",
        )
        assertNotNull(l)
        assertEquals("0.5.3", l!!.version)
        assertEquals(43929240L, l.size)
    }

    @Test fun parseRejectsHtmlFallbackAndNonHttps() {
        assertNull(UpdateCheck.parse("<!doctype html><html></html>"))
        assertNull(UpdateCheck.parse("""{"version":"0.5.3","apkUrl":"http://x/a.apk"}"""))
        assertNull(UpdateCheck.parse("""{"apkUrl":"https://x/a.apk"}"""))
    }

    @Test fun prereleaseLabelsOrderLikeSemver() {
        // 标签字典序：beta 之后是 dev、rc；与数字大小无关
        assertTrue(UpdateCheck.isNewer("0.6.0-dev.31", "0.6.0-rc.1"))
        assertTrue(UpdateCheck.isNewer("0.6.0-beta.1", "0.6.0-rc.1"))
        assertTrue(UpdateCheck.isNewer("0.6.0-beta.2", "0.6.0-beta.10"))
        assertFalse(UpdateCheck.isNewer("0.6.0-rc.1", "0.6.0-beta.9"))
        assertFalse(UpdateCheck.isNewer("0.6.0-beta.1", "0.6.0-beta.1"))
        // 段多的大：beta < beta.1
        assertTrue(UpdateCheck.isNewer("0.6.0-beta", "0.6.0-beta.1"))
    }

    @Test fun buildMetadataIgnoredAndShaSuffixDoesNotBreak() {
        assertFalse(UpdateCheck.isNewer("0.5.4+7", "0.5.4+9"))
        assertTrue(UpdateCheck.isNewer("0.5.4-dev.1a2b3c4d", "0.5.4"))
        assertFalse(UpdateCheck.isNewer("0.5.4-dev.", "0.5.4"))
    }

    private val manifest = """
        {"version":"0.5.4","apkUrl":"https://d/a.apk",
         "beta":{"version":"0.6.0-beta.1","apkUrl":"https://d/b.apk"}}
    """.trimIndent()

    @Test fun betaIsParsedAndPickedOnlyWhenOptedIn() {
        val l = UpdateCheck.parse(manifest)!!
        assertEquals("0.6.0-beta.1", l.beta?.version)
        assertTrue(l.beta!!.isBeta)
        assertEquals("0.5.4", UpdateCheck.pick(l, includeBeta = false).version)
        assertEquals("0.6.0-beta.1", UpdateCheck.pick(l, includeBeta = true).version)
    }

    @Test fun staleBetaNeverBeatsStable() {
        val l = UpdateCheck.parse(
            """{"version":"0.6.0","apkUrl":"https://d/a.apk","beta":{"version":"0.6.0-beta.1","apkUrl":"https://d/b.apk"}}""",
        )!!
        assertEquals("0.6.0", UpdateCheck.pick(l, includeBeta = true).version)
    }

    @Test fun brokenBetaIsDroppedNotFatal() {
        val l = UpdateCheck.parse("""{"version":"0.5.4","apkUrl":"https://d/a.apk","beta":{"version":"x"}}""")!!
        assertNull(l.beta)
        assertEquals("0.5.4", UpdateCheck.pick(l, includeBeta = true).version)
    }
}
