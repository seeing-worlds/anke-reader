package com.anke.reader

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class NgaException(message: String, val code: Int? = null) : Exception(message)

class NgaRawSub(
    val pid: Long,
    val uid: Long,
    val name: String,
    val ts: Long,
    val raw: String,
    /** 头像地址：NGA 给就用，没给就是空串，界面退回色块。 */
    val avatar: String = "",
)

class NgaRawFloor(
    val pid: Long,
    val lou: Int,
    val uid: Long,
    val name: String,
    val ts: Long,
    val likes: Int,
    val raw: String,
    val subs: List<NgaRawSub>,
    val avatar: String = "",
)

class NgaPage(
    val code: Int,
    val msg: String,
    val title: String,
    val author: String,
    val authorId: Long,
    val forum: String,
    val totalPage: Int,
    val floors: List<NgaRawFloor>,
)

/** NGA 接口客户端：POST app_api.php?__lib=post&__act=list（与桌面/AnkeShelf 同一套接口）。 */
class NgaClient(private val cfg: Store.Config = Store.loadConfig()) {

    val configured: Boolean get() = cfg.configured

    private val base: String = cfg.base.trimEnd('/')

    /** 只有 NGA 自己的域名才带 Cookie/Referer；帖子里引用的第三方图床别收到我们的登录态。 */
    private fun isNgaHost(host: String?): Boolean {
        val h = (host ?: "").lowercase()
        return h == "nga.cn" || h.endsWith(".nga.cn") ||
            h == "ngabbs.com" || h.endsWith(".ngabbs.com") ||
            h == "ngacn.cc" || h.endsWith(".ngacn.cc") ||
            h == "178.com" || h.endsWith(".178.com")
    }

    private fun headers(conn: HttpURLConnection, image: Boolean = false) {
        conn.setRequestProperty("User-Agent", cfg.ua.ifBlank { DEFAULT_UA })
        if (image) {
            conn.setRequestProperty(
                "Accept",
                "image/avif,image/webp,image/*,audio/*,*/*;q=0.8",
            )
        } else {
            conn.setRequestProperty("Accept", "*/*")
        }
        if (!isNgaHost(conn.url?.host)) return
        conn.setRequestProperty("Referer", "https://bbs.nga.cn/")
        val cookie = buildString {
            if (cfg.uid.isNotBlank()) append("ngaPassportUid=${cfg.uid}")
            if (cfg.cid.isNotBlank()) {
                if (isNotEmpty()) append("; ")
                append("ngaPassportCid=${cfg.cid}")
            }
        }
        if (cookie.isNotEmpty()) conn.setRequestProperty("Cookie", cookie)
    }

    /** 一页只请求一次：失败就往上抛，由任务层直接报「下载失败」，不重试不兜底。 */
    fun fetchPage(tid: Long, page: Int = 1, authorId: Long = 0): NgaPage {
        if (!configured) throw NgaException("尚未配置 NGA Cookie（ngaPassportUid / ngaPassportCid）")
        return parsePage(postForm("app_api.php?__lib=post&__act=list", mapOf(
            "page" to page.toString(),
            "tid" to tid.toString(),
        ) + if (authorId > 0) mapOf("authorid" to authorId.toString()) else emptyMap()))
    }

    private fun postForm(path: String, data: Map<String, String>): String {
        val form = data.entries.joinToString("&") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }
        val conn = (URL("$base/$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            headers(this)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        try {
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.readText() ?: ""
            if (code !in 200..299) throw NgaException("NGA 请求失败：HTTP $code")
            return text
        } catch (e: NgaException) {
            throw e
        } catch (e: Exception) {
            throw NgaException("无法连接 NGA：${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    /** 不能当图片代理去访问回环/内网/链路本地地址，也不能无上限读响应体。 */
    internal fun isBlockedImageAddress(addr: java.net.InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) return true
        val b = addr.address
        if (b.size == 4) {
            val a = b[0].toInt() and 0xff
            val c = b[1].toInt() and 0xff
            if (a == 100 && c in 64..127) return true // CGNAT 100.64.0.0/10
        } else if (b.size == 16 && (b[0].toInt() and 0xfe) == 0xfc) {
            return true // IPv6 ULA fc00::/7
        }
        return false
    }

    private fun ensurePublicImageUrl(u: URL) {
        if (u.protocol != "http" && u.protocol != "https") throw NgaException("只支持 http/https 媒体地址")
        val host = u.host
        if (host.isNullOrBlank() || host.equals("localhost", ignoreCase = true)) throw NgaException("不允许访问本机或内网地址")
        val addrs = try { java.net.InetAddress.getAllByName(host) } catch (e: Exception) {
            throw NgaException("无法解析媒体地址：${e.message}")
        }
        if (addrs.any { isBlockedImageAddress(it) }) throw NgaException("不允许访问本机或内网地址")
    }

    fun fetchImage(url: String): Pair<String, ByteArray> {
        var current = URL(url)
        var hops = 0
        while (true) {
            ensurePublicImageUrl(current)
            val conn = (current.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 30000
                // 重定向要逐跳校验目标地址，不能让 HttpURLConnection 自动跟去 127.0.0.1。
                instanceFollowRedirects = false
                headers(this, image = true)
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (loc.isNullOrBlank()) throw NgaException("媒体重定向缺少 Location")
                    if (++hops > 3) throw NgaException("媒体重定向次数过多")
                    current = URL(current, loc)
                    continue
                }
                if (code !in 200..299) throw NgaException("媒体请求失败：HTTP $code")
                val type = conn.contentType ?: "application/octet-stream"
                // 这个代理同时服务图片和作者上传的音频（<audio src>），别再按图片拦
                val okType = type.lowercase().let {
                    it.startsWith("image/") || it.startsWith("audio/") ||
                        it.startsWith("video/") || it.startsWith("application/octet-stream")
                }
                if (!okType) {
                    throw NgaException("该地址返回的内容无法播放（$type）")
                }
                if (conn.contentLengthLong > MAX_MEDIA_BYTES) throw NgaException("媒体文件太大")
                val bytes = conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_MEDIA_BYTES) throw NgaException("媒体文件太大")
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                return (if (type.contains("/")) type else "image/jpeg") to bytes
            } catch (e: NgaException) {
                throw e
            } catch (e: Exception) {
                throw NgaException("图片下载失败：${e.message}")
            } finally {
                conn.disconnect()
            }
        }
    }

    /** 解析一页 app_api 响应（internal 以便单测用固定 fixture 回归）。 */
    internal fun parsePage(text: String): NgaPage {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            val title = Regex("<title>([^<]*)</title>", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1) ?: ""
            throw NgaException("NGA 返回的不是 JSON（${title.ifBlank { "页面可能被拦截或需要登录" }}）")
        }
        val code = Json.optInt(root, "code", -1)
        if (code != 0) throw NgaException(explain(code, Json.optString(root, "msg")), code)
        val result = root.optJSONArray("result") ?: JSONArray()
        val floors = ArrayList<NgaRawFloor>(result.length())
        for (i in 0 until result.length()) {
            result.optJSONObject(i)?.let { floors.add(normalizeFloor(it, false)) }
        }
        return NgaPage(
            code = code,
            msg = Json.optString(root, "msg"),
            title = Json.optString(root, "tsubject"),
            author = Json.optString(root, "tauthor"),
            authorId = Json.optLong(root, "tauthorid"),
            forum = Json.optString(root, "forum_name"),
            totalPage = Json.optInt(root, "totalPage", 1).coerceAtLeast(1),
            floors = floors,
        )
    }

    private fun normalizeFloor(item: JSONObject, isComment: Boolean): NgaRawFloor {
        val author = item.optJSONObject("author") ?: JSONObject()
        val comments = item.optJSONArray("comments") ?: JSONArray()
        val subs = ArrayList<NgaRawSub>(comments.length())
        for (i in 0 until comments.length()) {
            val c = comments.optJSONObject(i) ?: continue
            val a = c.optJSONObject("author") ?: JSONObject()
            val pid = Json.optLong(c, "pid")
            if (pid <= 0) continue
            subs.add(
                NgaRawSub(
                    pid = pid,
                    uid = Json.optLong(a, "uid"),
                    name = Json.optString(a, "username"),
                    ts = Json.optLong(c, "postdatetimestamp"),
                    raw = Json.optString(c, "content"),
                    avatar = avatarOf(a),
                ),
            )
        }
        val ts = Json.optLong(item, "postdatetimestamp")
        return NgaRawFloor(
            pid = Json.optLong(item, "pid"),
            lou = if (isComment) -1 else Json.optInt(item, "lou", -1),
            uid = Json.optLong(author, "uid"),
            name = Json.optString(author, "username"),
            ts = if (ts > 0) ts else System.currentTimeMillis() / 1000,
            likes = Json.optInt(item, "vote_good"),
            raw = Json.optString(item, "content"),
            subs = subs,
            avatar = avatarOf(author),
        )
    }

    /** 头像是可选的：NGA 在不同接口/版本里用不同键名，取第一个非空且是 http(s) 的。 */
    private fun avatarOf(a: JSONObject): String {
        for (k in arrayOf("avatar", "avatarUrl", "avatar_url", "head", "headUrl", "portrait")) {
            val v = a.optString(k).trim()
            if (v.isEmpty() || v == "null") continue
            val u = if (v.startsWith("//")) "https:$v" else v
            if (u.startsWith("http://") || u.startsWith("https://")) return u
        }
        return ""
    }

    companion object {
        private const val MAX_MEDIA_BYTES = 64 * 1024 * 1024

        const val DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        fun explain(code: Int, msg: String): String = when (code) {
            12 -> "NGA 提示未登录：请更新 Cookie（ngaPassportUid / ngaPassportCid）"
            4 -> "帖子不存在或已被删除"
            5 -> "帖子需要登录后查看（或权限不足）"
            8 -> "访问过于频繁，已被 NGA 限流，请稍后再试"
            2 -> "参数错误"
            else -> "NGA 返回代码 $code" + if (msg.isNotEmpty()) "：$msg" else ""
        }
    }
}

/** 取消信号 */
class CtrlException(message: String = "已取消") : Exception(message)
