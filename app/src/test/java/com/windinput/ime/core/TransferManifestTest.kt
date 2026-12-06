package com.windinput.ime.core

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** 互传任意文件（开发中）在清单里的形态：开关关时不露出任何入口 */
class TransferManifestTest {

    private val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
        .newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))

    private fun element(tag: String, name: String): Element {
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }.single { it.getAttribute("android:name") == name }
    }

    /** 收任意文件的分享入口：默认禁用，收 SEND / SEND_MULTIPLE 的任意类型，指向同一分享页 */
    @Test
    fun anyFileShareAliasIsDisabledByDefault() {
        val a = element("activity-alias", ".settings.ShareAnyFileAlias")
        assertEquals("false", a.getAttribute("android:enabled"))
        assertEquals(".settings.ShareToActivity", a.getAttribute("android:targetActivity"))
        val mimes = a.getElementsByTagName("data").let { d -> (0 until d.length).map { (d.item(it) as Element).getAttribute("android:mimeType") } }
        assertEquals(listOf("*/*", "*/*"), mimes)
        assertEquals("com.windinput.ime.settings.ShareAnyFileAlias", TransferFeature.SHARE_ANY_ALIAS)
    }

    /** 接收页、前台服务、通知按钮随开关整体启用 / 禁用，且都不导出 */
    @Test
    fun transferComponentsFollowSwitchAndAreNotExported() {
        for ((tag, name) in listOf(
            "activity" to ".settings.TransferActivity",
            "service" to ".core.TransferService",
            "receiver" to ".core.TransferActionReceiver",
        )) {
            val e = element(tag, name)
            assertEquals("$name 随开关", "\${anyFile}", e.getAttribute("android:enabled"))
            assertEquals("$name 不导出", "false", e.getAttribute("android:exported"))
        }
        assertEquals("dataSync", element("service", ".core.TransferService").getAttribute("android:foregroundServiceType"))
    }

    /** 开关关时入口复位为清单默认（禁用），开时启用 */
    @Test
    fun aliasStateFollowsSwitch() {
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, TransferFeature.aliasState(true))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, TransferFeature.aliasState(false))
    }

    /** 默认构建开关关（gradle 属性 anyFile 没给时） */
    @Test
    fun switchDefaultsOff() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("""(findProperty("anyFile") as String?)?.trim()?.toBoolean() ?: false"""))
    }
}
