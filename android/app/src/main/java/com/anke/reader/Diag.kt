package com.anke.reader

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 统一诊断日志：一条事件同时去三个地方
 *   1) logcat（tag=AnkeDiag）
 *   2) 内存环形缓冲（调试服务 /debug/log 读它，不怕被刷）
 *   3) getExternalFilesDir()/debug.log（PC 上 adb pull 就能拿到，不需要 root）
 *
 * 约定：event(name, kv...) 一条一行，方便 grep；敏感值先过 mask()。
 */
object Diag {
    private const val TAG = "AnkeDiag"
    private const val MAX_LINES = 1200
    private const val MAX_FILE_BYTES = 256 * 1024

    private val buf = ArrayDeque<String>()
    private val lock = Any()
    private val ts = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Volatile private var sink: File? = null
    @Volatile var enabled: Boolean = true

    /** 路径只在启动时算一次；外部目录不可写就退回内部目录。 */
    fun init(ctx: Context) {
        sink = runCatching {
            val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
            File(dir, "debug.log")
        }.getOrNull()
        event("diag", "file" to (sink?.absolutePath ?: "-"), "debug" to BuildConfig.DEBUG,
            "server" to BuildConfig.DIAG_SERVER, "dir" to BuildConfig.VERSION_NAME)
    }

    fun event(name: String, vararg kv: Pair<String, Any?>) {
        if (!enabled) return
        val sb = StringBuilder(64)
        // SimpleDateFormat 不是线程安全的；下载/渲染/WebView 线程会同时写诊断。
        sb.append(synchronized(lock) { ts.format(Date()) }).append(' ').append(name)
        for ((k, v) in kv) sb.append(' ').append(k).append('=').append(fmt(v))
        append(sb.toString())
    }

    /** 多行正文（比如原始 BBCode）：只留前 400 行，避免日志爆掉。 */
    fun text(name: String, body: String) {
        event(name, "len" to body.length)
        var n = 0
        for (l in body.lineSequence()) {
            if (n++ >= 400) { append("  | …"); break }
            append("  | " + l)
        }
    }

    /** 调试接口用：最近 n 行。 */
    fun snapshot(n: Int = 400): String = synchronized(lock) {
        val list = buf.toList()
        list.subList(maxOf(0, list.size - n), list.size).joinToString("\n")
    }

    /** cookie / uid 之类打码：只留头尾，够定位又不泄密。 */
    fun mask(v: String?): String {
        if (v.isNullOrBlank()) return "-"
        val s = v.trim()
        return if (s.length <= 8) "***" else s.take(4) + "***" + s.takeLast(2) + "(" + s.length + ")"
    }

    private fun fmt(v: Any?): String = when (v) {
        null -> "-"
        is String -> if (v.contains(' ') || v.contains('\n')) "\"" + v.replace("\n", "\\n").take(120) + "\"" else v.take(160)
        else -> v.toString().take(160)
    }

    private fun append(line: String) {
        Log.d(TAG, line)
        val f = sink
        synchronized(lock) {
            buf.addLast(line)
            while (buf.size > MAX_LINES) buf.removeFirst()
            // 轮转和 append 也必须在同一把锁里；原来多线程可互相删/改名/交错写坏日志。
            if (f != null) runCatching {
                if (f.exists() && f.length() > MAX_FILE_BYTES) {
                    val bak = File(f.parentFile, "debug.log.1")
                    bak.delete()
                    f.renameTo(bak)
                }
                f.appendText(line + "\n")
            }
        }
    }
}
