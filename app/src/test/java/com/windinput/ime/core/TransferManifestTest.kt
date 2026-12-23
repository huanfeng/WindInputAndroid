package com.windinput.ime.core

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 互传任意文件在清单里的形态：开关关时不露出任何入口。
 *
 * 限制：这里只读源清单（main 与 src/anyFile 两份）和 gradle 接线，不跑清单合并；合并后的结果（默认 APK 无前台服务权限与
 * 三个组件、开关 APK 都有）是用 aapt2 dump 构建产物人工核对的，见 Task 12 报告。
 */
class TransferManifestTest {

    private fun parse(path: String) = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = false }
        .newDocumentBuilder().parse(File(path))

    private val doc = parse("src/main/AndroidManifest.xml")
    private val overlay = parse("src/anyFile/AndroidManifest.xml")

    private fun elements(d: org.w3c.dom.Document, tag: String): List<Element> {
        val nodes = d.getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun element(tag: String, name: String, d: org.w3c.dom.Document = doc): Element =
        elements(d, tag).single { it.getAttribute("android:name") == name }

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

    /** 分享页自身不带过滤器、不导出；图片文字入口是默认禁用的别名，二者靠别名互斥（见 TransferFeature.shareEntryStates） */
    @Test
    fun shareActivityHasNoFilterAndImageTextAliasIsDisabled() {
        val act = element("activity", ".settings.ShareToActivity")
        assertEquals("false", act.getAttribute("android:exported"))
        assertEquals(0, act.getElementsByTagName("intent-filter").length)
        val a = element("activity-alias", ".settings.ShareImageTextAlias")
        assertEquals("false", a.getAttribute("android:enabled"))
        assertEquals(".settings.ShareToActivity", a.getAttribute("android:targetActivity"))
        val mimes = a.getElementsByTagName("data").let { d -> (0 until d.length).map { (d.item(it) as Element).getAttribute("android:mimeType") } }
        assertEquals(listOf("image/*", "text/plain", "image/*", "text/plain"), mimes)
        assertEquals("com.windinput.ime.settings.ShareImageTextAlias", TransferFeature.SHARE_IMAGE_TEXT_ALIAS)
    }

    /** 接收页、前台服务、通知按钮只在开关开的构建里合入（src/anyFile 的清单），且都不导出；默认清单里没有它们 */
    @Test
    fun transferComponentsOnlyInAnyFileOverlay() {
        for ((tag, name) in listOf(
            "activity" to "com.windinput.ime.settings.TransferActivity",
            "service" to "com.windinput.ime.core.TransferService",
            "receiver" to "com.windinput.ime.core.TransferActionReceiver",
        )) {
            assertEquals("$name 不导出", "false", element(tag, name, overlay).getAttribute("android:exported"))
            val short = name.removePrefix("com.windinput.ime")
            assertTrue("$name 不该在默认清单里", elements(doc, tag).none { it.getAttribute("android:name") in setOf(name, short) })
        }
        assertEquals(
            "dataSync",
            element("service", "com.windinput.ime.core.TransferService", overlay).getAttribute("android:foregroundServiceType"),
        )
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("""sourceSets.getByName("debug").manifest.srcFile("src/anyFile/AndroidManifest.xml")"""))
        assertTrue(gradle.contains("""sourceSets.getByName("release").manifest.srcFile("src/anyFile/AndroidManifest.xml")"""))
    }

    /** 开关关时入口复位为清单默认（禁用），开时启用 */
    @Test
    fun aliasStateFollowsSwitch() {
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, TransferFeature.aliasState(true))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, TransferFeature.aliasState(false))
    }

    /** 测试版开、正式版关：gradle 与核心构建脚本按同一个 versionName 判断，两边不一致时界面有入口、核心却不认 */
    @Test
    fun switchFollowsVersionOnBothSides() {
        val gradle = File("build.gradle.kts").readText()
        assertTrue(gradle.contains("""anyFileOverride ?: defaultConfig.versionName!!.contains('-')"""))
        val script = File("../scripts/build-rust.sh").readText()
        assertTrue(script.contains("""versionName = "[^"]+""""))
        assertTrue(script.contains("""[[ "${'$'}version" == *-* ]] && echo 1 || echo 0"""))
    }
}
