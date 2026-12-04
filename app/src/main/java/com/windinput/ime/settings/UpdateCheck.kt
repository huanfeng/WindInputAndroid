package com.windinput.ime.settings

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 「关于 → 检查更新」。
 *
 * **只在用户点了「检查更新」才联网**：启动、打开设置页、键盘工作时都不会发任何请求。
 * 请求就是对官网静态文件的一次 GET（与浏览器打开网页相同），不带输入内容，也不带设备标识。
 * 不自己下载安装：发现新版本只把 APK 直链交给浏览器，下载与安装由用户在系统里完成。
 *
 * 清单与电脑版同构：顶层是最新正式版，更新的预发布放在 `beta` 子对象。默认只看正式版；
 * 用户打开「接收测试版更新」（或当前装的本来就是测试构建）才把 `beta` 算进候选。
 *
 * 元数据由文档站 WindInputDocs 从 GitHub Release 同步生成（data/latest-android.json，
 * 见该仓 scripts/sync_android_release.py），APK 经下载网关（dl.windinput.com，会计数）。
 */
internal object UpdateCheck {
    /** 文档站产物里的 latest-android.json。用站点域名本身，不依赖 dl 域的路径改写 */
    const val ENDPOINT = "https://windinput.com/latest-android.json"

    private const val TIMEOUT_MS = 8_000
    /** 元数据只有几百字节；对方异常返回大文件（或把 HTML 回落页当 JSON）时早点放弃 */
    private const val MAX_BYTES = 64 * 1024

    data class Latest(
        val version: String,
        val apkUrl: String,
        val size: Long,
        val releaseNotesUrl: String,
        /** 文档站清单里的 `beta` 子对象（比正式版更新的预发布）；顶层的正式版里才有 */
        val beta: Latest? = null,
    ) {
        val isBeta: Boolean get() = version.substringBefore('+').contains('-')
    }

    sealed interface Result {
        data class UpToDate(val current: String, val latest: String) : Result
        data class Available(val latest: Latest) : Result
        data class Failed(val reason: String) : Result
    }

    /** 阻塞调用，放在 IO 线程。 */
    fun check(currentVersion: String, includeBeta: Boolean = false): Result {
        val body = try {
            fetch()
        } catch (e: java.io.IOException) {
            return Result.Failed("网络不可用或被系统限制联网")
        } catch (e: SecurityException) {
            return Result.Failed("没有网络权限")
        }
        val latest = parse(body) ?: return Result.Failed("官网返回的内容无法识别，稍后再试")
        val pick = pick(latest, includeBeta)
        return if (isNewer(currentVersion, pick.version)) Result.Available(pick)
        else Result.UpToDate(currentVersion, pick.version)
    }

    private fun fetch(): String {
        val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = true
            conn.requestMethod = "GET"
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw java.io.IOException("响应过大")
                }
            }
            return out.toString(Charsets.UTF_8.name())
        } finally {
            conn.disconnect()
        }
    }

    /** 解析失败（含静态托管回落成 HTML 首页的情况）返回 null。只认 https 的 APK 直链。 */
    internal fun parse(json: String): Latest? = try {
        val o = JSONObject(json)
        val version = o.getString("version")
        val apk = o.getString("apkUrl")
        if (version.isBlank() || !apk.startsWith("https://")) null
        else Latest(
            version, apk, o.optLong("size"), o.optString("releaseNotesUrl"),
            // beta 条目坏了就当没有，不连累正式版
            beta = o.optJSONObject("beta")?.let { parse(it.toString()) },
        )
    } catch (e: org.json.JSONException) {
        null
    }

    /** 候选里取最新的：开了测试版且 beta 比顶层新才选 beta */
    internal fun pick(latest: Latest, includeBeta: Boolean): Latest {
        val beta = latest.beta?.takeIf { includeBeta } ?: return latest
        return if (isNewer(latest.version, beta.version)) beta else latest
    }

    /**
     * latest 是否比 current 新，按 semver 优先级：先比 `主.次.补丁`；核心相同时正式版新于预发布，
     * 预发布按 `.` 分段逐段比（数字段按数值，数字段小于字母段，字母段按字典序：alpha < beta < dev < rc，
     * 段多的大）。`+构建` 部分忽略。解析不出来的当作「不更新」，宁可漏提示也不误导。
     */
    internal fun isNewer(current: String, latest: String): Boolean {
        val c = parseVersion(current) ?: return false
        val l = parseVersion(latest) ?: return false
        return compareVersion(l, c) > 0
    }

    private class Ver(val core: List<Int>, val pre: List<String>?)

    private fun parseVersion(v: String): Ver? {
        val s = v.trim().removePrefix("v").substringBefore('+')
        val nums = s.substringBefore('-').split('.').map { it.toIntOrNull() ?: return null }
        if (nums.isEmpty()) return null
        val pre = if ('-' in s) s.substringAfter('-').split('.').also { if (it.any(String::isEmpty)) return null } else null
        return Ver(nums, pre)
    }

    private fun compareVersion(a: Ver, b: Ver): Int {
        for (i in 0 until maxOf(a.core.size, b.core.size)) {
            val d = a.core.getOrElse(i) { 0 }.compareTo(b.core.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        val ap = a.pre
        val bp = b.pre
        if (ap == null && bp == null) return 0
        if (ap == null) return 1
        if (bp == null) return -1
        for (i in 0 until minOf(ap.size, bp.size)) {
            val x = ap[i]
            val y = bp[i]
            val xn = x.toLongOrNull()
            val yn = y.toLongOrNull()
            val d = when {
                xn != null && yn != null -> xn.compareTo(yn)
                xn != null -> -1
                yn != null -> 1
                else -> x.compareTo(y)
            }
            if (d != 0) return d
        }
        return ap.size.compareTo(bp.size)
    }
}
