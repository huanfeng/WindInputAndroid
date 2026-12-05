package com.windinput.ime.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 隐私政策里写的事实要与清单一致：改了权限却忘了改政策，这里失败 */
class PrivacyPolicyTest {

    private val permissions = Regex("""<uses-permission\s+android:name="([^"]+)"""")
        .findAll(File("src/main/AndroidManifest.xml").readText())
        .map { it.groupValues[1] }
        .toSet()

    /** 政策写的是「只申请振动、网络、Wi-Fi 组播与网络状态（后两者只给局域网剪贴板同步）、通知（只给互传收到文件）」 */
    @Test
    fun manifestRequestsOnlyVibrateInternetMulticastNetworkStateAndNotifications() {
        assertEquals(
            setOf(
                "android.permission.VIBRATE",
                "android.permission.INTERNET",
                "android.permission.CHANGE_WIFI_MULTICAST_STATE",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.POST_NOTIFICATIONS",
            ),
            permissions,
        )
    }

    @Test
    fun policyCoversRequiredTopics() {
        val titles = PRIVACY_POLICY.map { it.first }
        for (t in listOf("联网", "启用时的系统提示", "数据只存本地", "权限用途", "删除数据")) {
            assertTrue("隐私政策缺「$t」", t in titles)
        }
    }
}
