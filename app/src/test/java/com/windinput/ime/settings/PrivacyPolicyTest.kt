package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 隐私政策里写的事实要与清单一致：改了权限却忘了改政策，这里失败 */
class PrivacyPolicyTest {

    private fun permissionsOf(path: String) = Regex("""<uses-permission\s+android:name="([^"]+)"""")
        .findAll(File(path).readText())
        .map { it.groupValues[1] }
        .toSet()

    /** 默认构建只合入 main 的清单 */
    private val permissions = permissionsOf("src/main/AndroidManifest.xml")

    /** 带互传任意文件的构建另叠加 src/anyFile 的清单 */
    private val anyFilePermissions = permissions + permissionsOf("src/anyFile/AndroidManifest.xml")

    private val base = setOf(
        "android.permission.VIBRATE",
        "android.permission.INTERNET",
        "android.permission.CHANGE_WIFI_MULTICAST_STATE",
        "android.permission.ACCESS_NETWORK_STATE",
        "android.permission.POST_NOTIFICATIONS",
    )

    /** 默认构建：只申请振动、网络、Wi-Fi 组播与网络状态（后两者只给局域网剪贴板同步）、通知（只给互传收到文件）；政策不提前台服务 */
    @Test
    fun defaultBuildRequestsOnlyBasePermissions() {
        assertEquals(base, permissions)
        val perms = privacyPolicy(anyFile = false).first { it.first == "权限用途" }.second
        assertFalse("默认构建的政策不该提前台服务", "前台服务" in perms)
    }

    /** 带互传任意文件的构建（测试版）：另有前台服务两项，政策「权限用途」交代它 */
    @Test
    fun anyFileBuildAddsForegroundServiceAndPolicyLine() {
        assertEquals(
            base + setOf("android.permission.FOREGROUND_SERVICE", "android.permission.FOREGROUND_SERVICE_DATA_SYNC"),
            anyFilePermissions,
        )
        val perms = privacyPolicy(anyFile = true).first { it.first == "权限用途" }.second
        assertTrue("政策缺前台服务的用途", PRIVACY_FGS_LINE in perms)
    }

    /** 设备互联除文字外还收发图片与文件，官方同步会连清风的服务器：政策都要写到 */
    @Test
    fun networkSectionCoversLinkAndOfficialSync() {
        val net = privacyPolicy(anyFile = true).first { it.first == "联网" }.second
        for (t in listOf("官方同步", "设备互联", "图片", "文件互传", "下载/清风接收")) {
            assertTrue("政策「联网」缺「$t」", t in net)
        }
    }

    @Test
    fun policyCoversRequiredTopics() {
        val titles = privacyPolicy(anyFile = false).map { it.first }
        for (t in listOf("联网", "启用时的系统提示", "数据只存本地", "权限用途", "删除数据")) {
            assertTrue("隐私政策缺「$t」", t in titles)
        }
    }
}
