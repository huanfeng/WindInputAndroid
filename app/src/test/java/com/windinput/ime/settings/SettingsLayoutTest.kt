package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 大屏分栏规则（docs/superpowers/specs/2026-12-07-settings-large-screen-design.md）；鸿蒙 SettingsLayout.test.ts 用例一一对应 */
class SettingsLayoutTest {

    @Test
    fun phoneNeverSplits() = assertFalse(SettingsLayout.split(largeDevice = false, widthDp = 900))

    @Test
    fun largeDeviceSplitsAt600() {
        assertFalse(SettingsLayout.split(largeDevice = true, widthDp = 599))
        assertTrue(SettingsLayout.split(largeDevice = true, widthDp = 600))
    }

    @Test
    fun navWidthWidensAt1000() {
        assertEquals(300, SettingsLayout.navWidth(999))
        assertEquals(340, SettingsLayout.navWidth(1000))
    }

    @Test
    fun defaultPageSkipsHidden() {
        val pages = listOf(
            SettingPage("scheme_form", "方案设置", SettingsManifest.HIDDEN_SEGMENT),
            SettingPage("schema", "方案", "shared"),
            SettingPage("input", "输入", "shared"),
        )
        assertEquals("schema", SettingsLayout.defaultPage(pages))
    }

    @Test
    fun defaultPageOfRealManifestIsSchema() {
        val manifest = SettingsManifest.parse(File("src/main/assets/data/settings_manifest.toml").readText())
        assertEquals("schema", SettingsLayout.defaultPage(manifest.pages))
    }

    @Test
    fun displayPageFillsHomeOnlyWhenSplit() {
        assertEquals("schema", SettingsLayout.displayPage(split = true, page = null, defaultPage = "schema"))
        assertNull(SettingsLayout.displayPage(split = false, page = null, defaultPage = "schema"))
        assertEquals("dict", SettingsLayout.displayPage(split = true, page = "dict", defaultPage = "schema"))
    }

    @Test
    fun showBackHidesAtSplitRoot() {
        assertFalse(SettingsLayout.showBack(split = true, depth = 1))
        assertTrue(SettingsLayout.showBack(split = true, depth = 2))
        assertTrue(SettingsLayout.showBack(split = false, depth = 1))
        assertFalse(SettingsLayout.showBack(split = false, depth = 0))
    }
}
