package com.windinput.ime.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.windinput.ime.WindInputApp
import com.windinput.ime.core.SyncHub
import org.json.JSONObject

/** 进行中的应用内登录（`login_start` 的 `app` 方式回执已到、还没结束）：只有这时才转交回跳 */
internal object OAuthCallback {
    @Volatile
    var pending: Boolean = false
}

/**
 * 官方同步授权回跳（[SyncModel.APP_REDIRECT]）：不显示界面，把回跳地址交给同步核心（`login_callback`），回到设置页。
 *
 * Manifest 只按 scheme 过滤，任何 `com.windinput.ime:` 链接都会进来：路径不对、或没有进行中的应用内登录时什么也不做，直接关掉。
 * 回跳地址带授权码，不写日志。
 */
class OAuthCallbackActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deliver(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        deliver(intent)
        finish()
    }

    private fun deliver(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val url = intent.dataString ?: return
        if (!SyncModel.isOAuthCallback(url) || !OAuthCallback.pending) return
        val app = applicationContext
        // 有进行中的登录时句柄与核心都已在；取用仍可能等锁，放后台线程
        Thread({
            try {
                val core = CoreAccess.obtainCore(app) ?: return@Thread
                SyncHub.get(app, core, (app as WindInputApp).dataDirs)
                    .command("login_callback", JSONObject().put("url", url).toString())
            } catch (_: Exception) {
                // 登录已结束或被取消：核心会在状态里给出结果，这里无事可做
            }
        }, "wind-oauth-callback").start()
        // 收掉叠在设置页上的授权页，设置页保留原状态（SINGLE_TOP 不重建）
        startActivity(
            Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}
