package com.anke.reader

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/** NGA 图床代理 + 磁盘缓存（原 server 的 /img）。 */
object Images {

    /** 这个地址是音频不是图片（决定失败时返回占位图还是 404）。 */
    private val AUDIO_URL = Regex(
        "\\.(mp3|m4a|aac|ogg|oga|opus|wav|flac|wma)(?:$|\\?)",
        RegexOption.IGNORE_CASE,
    )

    fun get(context: Context, url: String, avatar: Boolean = false): WebResourceResponse {
        val isAudio = AUDIO_URL.containsMatchIn(url)
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            android.util.Log.w("AnkeImg", "bad url: $url")
            return if (isAudio) mediaFailed() else placeholder("图片地址无效")
        }
        val cache = Store.imageCacheFile(url)
        if (cache.isFile && cache.length() > 0) {
            return try {
                val bytes = cache.readBytes()
                response(sniff(bytes), bytes)
            } catch (e: Exception) {
                if (isAudio) mediaFailed() else placeholder("缓存读取失败")
            }
        }
        return try {
            val (type, bytes) = NgaClient().fetchImage(url)
            try {
                // 不能直接 writeBytes 到最终文件：并发/进程中断会留下 length>0 的截断文件，
                // 之后每次只读这个坏文件、永不回源。写独立 tmp，再原子 rename。
                if (bytes.isNotEmpty()) {
                    val tmp = java.io.File.createTempFile("img-", ".tmp", cache.parentFile)
                    try {
                        tmp.writeBytes(bytes)
                        if (!tmp.renameTo(cache)) { cache.delete(); if (!tmp.renameTo(cache)) throw java.io.IOException("cache rename failed") }
                    } finally {
                        if (tmp.exists()) tmp.delete()
                    }
                }
            } catch (e: Exception) {
                // 缓存失败不影响显示
            }
            response(type, bytes)
        } catch (e: Exception) {
            android.util.Log.w("AnkeImg", "fail: $url -> ${e.message}")
            // 头像是可选的：失败就 404，前端 onerror 会把它摘掉、退回色块
            if (avatar) return notFound()
            // 音频失败给 404，让 <audio> 明确报错，而不是塞一张 SVG 装成能播
            if (isAudio) mediaFailed() else placeholder(e.message ?: "图片加载失败")
        }
    }

    private fun notFound(): WebResourceResponse {
        val res = WebResourceResponse("image/gif", null, ByteArrayInputStream(ByteArray(0)))
        res.setStatusCodeAndReasonPhrase(404, "Not Found")
        return res
    }

    /** 媒体拉取失败：返回 404，播放器会直接显示为不可用。 */
    private fun mediaFailed(): WebResourceResponse {
        val res = WebResourceResponse("audio/mpeg", null, ByteArrayInputStream(ByteArray(0)))
        res.setStatusCodeAndReasonPhrase(404, "Not Found")
        return res
    }

    private fun response(mime: String, bytes: ByteArray): WebResourceResponse {
        val res = WebResourceResponse(mime, null, ByteArrayInputStream(bytes))
        val headers = HashMap<String, String>()
        headers["Cache-Control"] = "public, max-age=604800"
        // <audio> 需要知道总长度才会开始播放，缺了就一片空白
        headers["Content-Length"] = bytes.size.toString()
        headers["Accept-Ranges"] = "bytes"
        res.responseHeaders = headers
        return res
    }

    private fun sniff(b: ByteArray): String = when {
        b.size > 8 && b[0] == 0x89.toByte() && b[1] == 0x50.toByte() -> "image/png"
        b.size > 8 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "image/jpeg"
        b.size > 8 && b[0] == 0x47.toByte() && b[1] == 0x49.toByte() -> "image/gif"
        b.size > 12 && String(b, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        b.size > 12 && String(b, 4, 4, Charsets.US_ASCII) == "ftyp" -> "audio/mp4"
        b.size > 3 && b[0] == 0x49.toByte() && b[1] == 0x44.toByte() && b[2] == 0x33.toByte() -> "audio/mpeg"
        b.size > 2 && b[0] == 0xFF.toByte() && (b[1].toInt() and 0xE0) == 0xE0 -> "audio/mpeg"
        b.size > 4 && String(b, 0, 4, Charsets.US_ASCII) == "OggS" -> "audio/ogg"
        b.size > 4 && String(b, 0, 4, Charsets.US_ASCII) == "fLaC" -> "audio/flac"
        b.size > 4 && String(b, 0, 4, Charsets.US_ASCII) == "RIFF" -> "audio/wav"
        else -> "image/jpeg"
    }

    fun placeholder(msg: String): WebResourceResponse {
        val text = msg.take(28).replace("<", "").replace(">", "").replace("&", "")
        // 背景透明、文字半透明灰：深浅主题下都不突兀（以前写死浅灰，夜间很扎眼）
        val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"320\" height=\"90\">" +
            "<text x=\"16\" y=\"52\" font-size=\"13\" fill=\"rgba(140,138,134,0.85)\" " +
            "font-family=\"sans-serif\">$text</text></svg>"
        val res = WebResourceResponse("image/svg+xml", "utf-8", ByteArrayInputStream(svg.toByteArray()))
        res.setStatusCodeAndReasonPhrase(200, "OK")
        // 失败是暂时的，不能被 WebView 缓存住，否则会一直显示这张占位图
        res.responseHeaders = mapOf("Cache-Control" to "no-store, max-age=0")
        return res
    }
}
