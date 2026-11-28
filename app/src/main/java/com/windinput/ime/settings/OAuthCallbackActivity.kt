package com.windinput.ime.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.atomic.AtomicInteger
import com.windinput.ime.WindInputApp
import com.windinput.ime.core.SyncHub
import org.json.JSONObject

/**
 * 回跳门禁：记着当前存活的同步页界面状态（[register]）和等回跳的那次应用内登录属于谁（[arm]）。
 * 只有等回跳的会话仍是存活的那个时才转交，且只转交一次；界面状态重建或被回收后，遗留会话由新的界面状态清掉。
 */
internal class OAuthCallbackGate {
    enum class Delivery {
        /** 转交给核心 */
        DELIVER,
        /** 有等回跳的登录，但发起它的界面状态已不在：不转交，回到设置页由新的界面状态收拾 */
        INTERRUPTED,
        /** 没有等回跳的登录：什么也不做 */
        IGNORE,
    }

    private var alive: Int? = null
    private var pending: Int? = null

    /** 界面状态建立；返回有没有不属于它的遗留会话（已清掉，调用方要发 login_cancel 并提示） */
    @Synchronized
    fun register(owner: Int): Boolean {
        alive = owner
        val stale = pending != null && pending != owner
        if (stale) pending = null
        return stale
    }

    @Synchronized
    fun unregister(owner: Int) {
        if (alive == owner) alive = null
    }

    /** `app` 方式的 `login_start` 回执已到，开始等回跳 */
    @Synchronized
    fun arm(owner: Int) {
        pending = owner
    }

    /** 登录告一段落 */
    @Synchronized
    fun disarm(owner: Int) {
        if (pending == owner) pending = null
    }

    /** 收到回跳：会话仍存活就转交并清掉（一次性） */
    @Synchronized
    fun take(): Delivery = when (pending) {
        null -> Delivery.IGNORE
        alive -> {
            pending = null
            Delivery.DELIVER
        }
        else -> Delivery.INTERRUPTED
    }
}

/** 回跳地址合格时门禁的判定（[take] 只在此时调用）；不是回跳返回 null，什么也不做 */
internal fun callbackDelivery(url: String?, take: () -> OAuthCallbackGate.Delivery): OAuthCallbackGate.Delivery? =
    url?.takeIf(SyncModel::isOAuthCallback)?.let { take() }

/** 进程内唯一的回跳门禁与界面状态编号 */
internal object OAuthCallback {
    val gate = OAuthCallbackGate()
    private val seq = AtomicInteger()

    fun nextOwner(): Int = seq.incrementAndGet()
}

/**
 * 官方同步授权回跳（[SyncModel.APP_REDIRECT]）：不显示界面，把回跳地址交给同步核心（`login_callback`），回到设置页。
 *
 * Manifest 只按 scheme 过滤，任何 `com.windinput.ime:` 链接都会进来：路径不对时什么也不做，直接关掉；
 * 路径对但没有等回跳的应用内登录时不转交，同样回到设置页（见 [OAuthCallbackGate]）。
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
        val url = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString
        val delivery = callbackDelivery(url) { OAuthCallback.gate.take() } ?: return
        if (delivery == OAuthCallbackGate.Delivery.DELIVER) {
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
        }
        // 转交了、会话已中断（由设置页取消并提示）或没有等回跳的登录，都回到设置页
        backToSettings()
    }

    /** 收掉叠在设置页上的授权页，设置页保留原状态（SINGLE_TOP 不重建） */
    private fun backToSettings() {
        startActivity(
            Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
    }
}
