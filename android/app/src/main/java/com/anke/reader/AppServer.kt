package com.anke.reader

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * 原 Node 服务（server/server.mjs）的 Android 版本：同一个路由、同一套 JSON。
 * 由 WebView 的 shouldInterceptRequest 调用，运行在 WebView 的后台线程上，
 * 所以这里可以直接阻塞做网络请求。
 */
object AppServer {

    fun respond(
        context: Context,
        path: String,
        query: String,
        method: String,
        body: String,
    ): WebResourceResponse {
        Store.init(context)
        val q = Query(query)

        if (path == "/img") {
            return Images.get(context, q["u"] ?: "", avatar = q["ctx"] == "av")
        }

        if (path.startsWith("/api/")) {
            return try {
                text("application/json; charset=utf-8", Api.handle(path, q, method, body))
            } catch (e: Exception) {
                // 未处理的内部错误必须反映到 HTTP 状态；否则前端 api() 会把 error JSON 当成功响应。
                text("application/json; charset=utf-8", "{\"error\":${Json.str(e.message ?: "服务内部错误")}}", 500)
            }
        }

        return staticFile(context, path)
    }

    private fun staticFile(context: Context, path: String): WebResourceResponse {
        val rel = when {
            path == "/" || path.isEmpty() -> "index.html"
            else -> path.trimStart('/')
        }
        if (rel.contains("..")) return text("text/plain; charset=utf-8", "forbidden", 403)
        return try {
            val bytes = context.assets.open(rel).use { it.readBytes() }
            WebResourceResponse(mimeOf(rel), encodingOf(rel), ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            text("text/plain; charset=utf-8", "404", 404)
        }
    }

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html" -> "text/html"
        "js", "mjs" -> "text/javascript"
        "css" -> "text/css"
        "json" -> "application/json"
        "webmanifest" -> "application/manifest+json"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "ico" -> "image/x-icon"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        else -> "application/octet-stream"
    }

    private fun encodingOf(name: String): String? =
        if (mimeOf(name).startsWith("text/") || mimeOf(name).contains("json") ||
            mimeOf(name).contains("svg") || mimeOf(name).contains("manifest")
        ) "utf-8" else null

    fun text(mime: String, body: String, code: Int = 200): WebResourceResponse {
        val stream = ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
        val res = WebResourceResponse(mime, "utf-8", stream)
        res.setStatusCodeAndReasonPhrase(code, if (code == 200) "OK" else "Error")
        // 接口数据不缓存：重新分章 / 重下之后，WebView 还拿着老响应就会看到串章的内容
        if (mime.startsWith("application/json")) {
            res.responseHeaders = hashMapOf("Cache-Control" to "no-store")
        }
        return res
    }

    fun error(message: String): WebResourceResponse =
        text("application/json; charset=utf-8", "{\"error\":${Json.str(message)}}", 500)
}

/** 极简 query 解析（没有 URLDecoder 的 + 语义问题，统一按 %XX 与 + 处理）。 */
class Query(raw: String) {
    private val map = HashMap<String, String>()

    init {
        if (raw.isNotEmpty()) {
            for (pair in raw.split('&')) {
                if (pair.isEmpty()) continue
                val i = pair.indexOf('=')
                val k = if (i < 0) pair else pair.substring(0, i)
                val v = if (i < 0) "" else pair.substring(i + 1)
                map[java.net.URLDecoder.decode(k, "UTF-8")] = java.net.URLDecoder.decode(v, "UTF-8")
            }
        }
    }

    operator fun get(key: String): String? = map[key]
    fun has(key: String): Boolean = map.containsKey(key)
}
