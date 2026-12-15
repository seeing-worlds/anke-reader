package com.anke.reader

import android.content.Context

/**
 * 调试服务的壳：真正的实现在 src/debug/，release 构建里根本不会编译进去。
 * 这里用反射按名字加载，所以 main 对 debug 源码零编译依赖；
 * release 里 BuildConfig.DIAG_SERVER=false，直接返回，连反射都不会发生。
 */
object DiagServer {
    @Volatile private var started = false

    fun startIfEnabled(ctx: Context) {
        if (!BuildConfig.DIAG_SERVER) return
        if (started) return
        started = true
        val ok = runCatching {
            val cls = Class.forName("com.anke.reader.DiagServerImpl")
            val run = cls.getDeclaredConstructor(Context::class.java).newInstance(ctx) as Runnable
            Thread(run, "diag-server").apply { isDaemon = true }.start()
            true
        }.getOrElse { e ->
            Diag.event("diag-server", "start" to false, "err" to (e.message ?: e.toString()))
            false
        }
        if (ok) Diag.event("diag-server", "start" to true, "port" to 7788)
    }
}