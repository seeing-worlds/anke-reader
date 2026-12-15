package com.anke.reader

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/**
 * 调试服务：只监听 127.0.0.1:7788，只在 debug 构建里编译。
 * 用法（PC 侧）：adb forward tcp:7788 tcp:7788，然后（所有请求都要带 X-Anke-Debug: 1，防止本机网页 CSRF）
 *   curl -H 'X-Anke-Debug: 1' http://127.0.0.1:7788/debug/state
 *   curl -H 'X-Anke-Debug: 1' -X POST http://127.0.0.1:7788/debug/selftest
 *   curl -H 'X-Anke-Debug: 1' -X POST http://127.0.0.1:7788/debug/check/<书id>
 */
class DiagServerImpl(private val ctx: Context) : Runnable {

    override fun run() {
        val server = runCatching {
            ServerSocket(7788, 16, InetAddress.getByName("127.0.0.1"))
        }.getOrElse { e ->
            Diag.event("diag-server", "bind" to "fail", "err" to (e.message ?: ""))
            return
        }
        Diag.event("diag-server", "listen" to "127.0.0.1:7788", "external" to (ctx.getExternalFilesDir(null) != null))
        while (true) {
            val sock = runCatching { server.accept() }.getOrNull() ?: continue
            runCatching { handle(sock) }
            runCatching { sock.close() }
        }
    }

    private fun handle(sock: Socket) {
        sock.soTimeout = 8000
        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
        val requestLine = reader.readLine() ?: return
        val parts = requestLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0].uppercase()
        val target = parts[1]
        var contentLength = 0
        var hasDebugHeader = false
        while (true) {
            val h = reader.readLine() ?: break
            if (h.isEmpty()) break
            if (h.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = h.substringAfter(':').trim().toIntOrNull() ?: 0
            }
            if (h.startsWith("X-Anke-Debug:", ignoreCase = true) && h.substringAfter(':').trim() == "1") {
                hasDebugHeader = true
            }
        }
        // 浏览器跨域发自定义头会先预检；本服务不应答 CORS 预检，也没有这个头，
        // 这样本机网页不能靠 <img>/fetch(no-cors) 偷调 /debug/api 改配置或触发下载。
        // adb/curl 工具加一行 -H 'X-Anke-Debug: 1' 即可。
        if (!hasDebugHeader) {
            respond(sock, "{\"error\":\"missing X-Anke-Debug header\"}")
            return
        }
        var bodyText = ""
        if (contentLength in 1..262144) {
            val buf = CharArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = reader.read(buf, read, contentLength - read)
                if (n <= 0) break
                read += n
            }
            bodyText = String(buf, 0, read)
        }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        val started = System.currentTimeMillis()
        val json = try {
            route(method, path, query, bodyText)
        } catch (e: Exception) {
            Diag.event("http-err", "path" to path, "err" to (e.message ?: e.toString()))
            "{\"error\":\"" + (e.message ?: e.toString()).replace("\"", "'") + "\"}"
        }
        val cost = System.currentTimeMillis() - started
        Diag.event("http", "m" to method, "path" to path, "ms" to cost, "bytes" to json.length)
        respond(sock, json)
    }

    private fun route(method: String, path: String, query: String, body: String): String {
        val q = parseQuery(query)
        val seg = path.trim('/').split('/')
        if (seg.size < 2 || seg[0] != "debug") return err("unknown endpoint")
        val name = seg[1]
        val a = seg.getOrNull(2)
        val b = seg.getOrNull(3)
        return when {
            name == "state" -> Api.debugShelfState()
            name == "log" -> {
                val n = (q["n"] ?: "400").toIntOrNull() ?: 400
                JSONObject().put("n", n).put("text", Diag.snapshot(n)).toString()
            }
            name == "tasks" -> Tasks.allJson()
            name == "book" && a != null -> Api.debugBook(a)
            name == "floors" && a != null -> Api.debugFloors(
                a, (q["from"] ?: "0").toIntOrNull() ?: 0, (q["n"] ?: "20").toIntOrNull() ?: 20,
            )
            name == "render" && a != null && b != null -> Api.debugRender(a, b.toIntOrNull() ?: 0)
            name == "selftest" -> Api.debugSelftest()
            // 通用逃生口：/debug/api/<子路径>?查询 直接转给 Api.handle，方便脚本化测试下载等流程
            name == "api" -> Api.handle("/api/" + seg.drop(2).joinToString("/"), Query(query), method, body)
            (name == "check" || name == "update" || name == "fixnames" || name == "rebuild") && a != null ->
                if (method == "POST") Api.debugAction(name, a) else err("use POST")
            else -> err("unknown endpoint: " + path)
        }
    }

    private fun err(msg: String): String = JSONObject().put("error", msg).toString()

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        for (kv in raw.split('&')) {
            if (kv.isEmpty()) continue
            val k = kv.substringBefore('=')
            val v = if (kv.contains('=')) kv.substringAfter('=') else ""
            out[URLDecoder.decode(k, "UTF-8")] = URLDecoder.decode(v, "UTF-8")
        }
        return out
    }

    private fun respond(sock: Socket, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n" +
            "Content-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n"
        val out = sock.getOutputStream()
        out.write(head.toByteArray(Charsets.US_ASCII))
        out.write(bytes)
        out.flush()
    }
}
