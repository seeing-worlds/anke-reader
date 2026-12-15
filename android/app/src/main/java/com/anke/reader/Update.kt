package com.anke.reader

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 查 GitHub 上最新的 Release 来判断有没有新版。
 * 只做「检查」：查到之后把版本号和下载页地址交给前端，装包交给系统浏览器/用户自己点。
 */
object UpdateChecker {
    private const val OWNER_REPO = "seeing-worlds/anke-reader"
    private const val API = "https://api.github.com/repos/seeing-worlds/anke-reader/releases/latest"
    private const val RELEASES = "https://github.com/seeing-worlds/anke-reader/releases"

    fun check(): String {
        return try {
            parseRelease(fetch(API), BuildConfig.VERSION_NAME)
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", explain(e)).toString()
        }
    }

    /** 纯解析：把 GitHub 的 release JSON 变成前端要的结果（可离线单测）。 */
    internal fun parseRelease(text: String, current: String): String {
        return try {
            val root = JSONObject(text)
            val tag = Json.optString(root, "tag_name").trim()
            val latest = tag.removePrefix("v").removePrefix("V")
            // beta 包和它的正式版视为同一版本：升级 beta 时不该被提示「去升你的正式版」
            val currentBase = current.substringBefore("-beta")
            val hasUpdate = latest.isNotBlank() && compare(latest, currentBase) > 0
            JSONObject()
                .put("ok", true)
                .put("current", current)
                .put("latest", latest)
                .put("name", Json.optString(root, "name"))
                .put("notes", Json.optString(root, "body"))
                .put("publishedAt", Json.optString(root, "published_at"))
                .put("url", Json.optString(root, "html_url").ifBlank { RELEASES })
                .put("hasUpdate", hasUpdate)
                .put("isBeta", current.contains("-beta"))
                .toString()
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "解析 GitHub 响应失败：" + (e.message ?: e.toString())).toString()
        }
    }

    /** 版本比较：先逐段比数字，同号时正式版 > beta 版。返回 >0 表示 a 比 b 新。 */
    internal fun compare(a: String, b: String): Int {
        val x = core(a)
        val y = core(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i) ?: 0) - (y.getOrNull(i) ?: 0)
            if (d != 0) return if (d > 0) 1 else -1
        }
        val aBeta = a.contains("-beta")
        val bBeta = b.contains("-beta")
        return when {
            aBeta == bBeta -> 0
            aBeta -> -1
            else -> 1
        }
    }

    private fun core(v: String): List<Int> =
        v.substringBefore("-").split('.').map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    private fun explain(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "连不上 GitHub（域名解析失败），可以直接去 Releases 页面看"
        is java.net.SocketTimeoutException -> "GitHub 响应超时，稍后再试"
        is java.net.ConnectException -> "连不上 GitHub（网络被阻断或需要代理），可以直接去 Releases 页面看"
        is java.net.SocketException -> "网络连接被重置，稍后再试"
        else -> e.message ?: e.toString()
    }

    private fun fetch(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "AnkeReader/" + BuildConfig.VERSION_NAME)
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("GitHub 返回 $code")
            text
        } finally {
            conn.disconnect()
        }
    }
}
