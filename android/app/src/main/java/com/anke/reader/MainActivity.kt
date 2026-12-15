package com.anke.reader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JsResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText

/**
 * 整个 App 就是一个全屏 WebView，界面是仓库根 web/ 里那套（原样打进 assets）。
 *
 * 关键点：页面运行在虚拟域名 https://anke.local 下，由 shouldInterceptRequest
 * 把请求接住——静态文件从 assets 出，接口请求走 Kotlin 侧的 AppServer（就是原来
 * Node 服务的路由），/img 走图床代理。这样前端 fetch('/api/state')、
 * <img src="/img?u=..."> 一行都不用改。
 */
class MainActivity : Activity() {

    /** 当前阅读主题是不是夜间（用于给原生对话框选配色）。 */
    @Volatile
    private var uiDark = false

    /** alert / confirm / prompt 的对话框主题：跟随阅读主题。 */
    private fun dialogTheme(): Int = if (uiDark) {
        android.R.style.Theme_DeviceDefault_Dialog_Alert
    } else {
        android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
    }


    private lateinit var web: WebView
    private lateinit var container: android.widget.FrameLayout

    /** 状态栏/导航栏跟着阅读主题走：夜间用深色底 + 浅色图标。 */
    private fun applyThemeChrome(dark: Boolean, bg: Int = Color.parseColor(BG_LIGHT)) {
        container.setBackgroundColor(bg)
        web.setBackgroundColor(bg)
        @Suppress("DEPRECATION")
        window.statusBarColor = bg
        @Suppress("DEPRECATION")
        window.navigationBarColor = bg
        val lightMask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else lightMask, lightMask)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (dark) {
                0
            } else {
                android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
                    android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.init(this)
        DiagServer.startIfEnabled(this)

        web = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.parseColor("#F7F5F1"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                cacheMode = WebSettings.LOAD_DEFAULT
                useWideViewPort = true
                loadWithOverviewMode = false
                textZoom = 100
                mediaPlaybackRequiresUserGesture = true
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? {
                    val url = request.url
                    if (url.host != HOST) return null
                    return try {
                        AppServer.respond(
                            context = applicationContext,
                            path = url.path ?: "/",
                            // 传仍未解码的 original query；AppServer.Query 会统一解码一次。
                            // url.query 已经解码过，再给 Query 会二次解码，把 u=...%26... 里的 & 重新当分隔符。
                            query = url.encodedQuery ?: "",
                            method = request.method ?: "GET",
                            body = readBody(request),
                        )
                    } catch (e: Exception) {
                        AppServer.error("服务内部错误：${e.message}")
                    }
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest,
                ): Boolean {
                    val url = request.url
                    if (url.host == HOST) return false
                    // 外链（引用里的 NGA 链接等）交给系统浏览器
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, url))
                        true
                    } catch (e: Exception) {
                        true
                    }
                }
            }

            // 没有 WebChromeClient 时 alert/confirm/prompt 会被静默丢弃
            webChromeClient = object : WebChromeClient() {
                override fun onJsAlert(view: WebView, url: String, message: String, result: JsResult): Boolean {
                    AlertDialog.Builder(this@MainActivity, dialogTheme())
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm() }
                        .setOnCancelListener { result.cancel() }
                        .show()
                    return true
                }

                override fun onJsConfirm(view: WebView, url: String, message: String, result: JsResult): Boolean {
                    AlertDialog.Builder(this@MainActivity, dialogTheme())
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm() }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> result.cancel() }
                        .setOnCancelListener { result.cancel() }
                        .show()
                    return true
                }

                override fun onJsPrompt(
                    view: WebView,
                    url: String,
                    message: String,
                    defaultValue: String,
                    result: android.webkit.JsPromptResult,
                ): Boolean {
                    val input = EditText(this@MainActivity).apply {
                        inputType = InputType.TYPE_CLASS_TEXT
                        setText(defaultValue)
                        setSelection(text.length)
                    }
                    AlertDialog.Builder(this@MainActivity, dialogTheme())
                        .setMessage(message)
                        .setView(input)
                        .setPositiveButton(android.R.string.ok) { _, _ -> result.confirm(input.text.toString()) }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> result.cancel() }
                        .setOnCancelListener { result.cancel() }
                        .show()
                    return true
                }

                override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                    val text = msg.message()
                    Log.d("AnkeWeb", "$text @${msg.lineNumber()}")
                    // 前端的结构化日志（[check] / [open] / [auto-*] / [chrome] …）也抄一份进 Diag，
                    // 这样 /debug/log 和 debug.log 里前端后端能对上时间线。
                    if (text.startsWith("[")) Diag.event("web", "msg" to text.take(300))
                    return true
                }
            }
        }

        // WebView 不认自己的 padding（内容由 Chromium 合成器绘制到整个 surface），
        // 所以外面套一层容器，把系统栏高度做成容器的 padding。
        container = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor(BG_LIGHT))
        }
        container.addView(
            web,
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        setContentView(container)

        // 应用内登录：网页里的「浏览器登录」按钮调到这儿
        web.addJavascriptInterface(
            object {
                @android.webkit.JavascriptInterface
                fun openNgaLogin() {
                    runOnUiThread {
                        startActivityForResult(
                            Intent(this@MainActivity, LoginActivity::class.java),
                            REQ_LOGIN,
                        )
                    }
                }

                /** 用系统浏览器打开链接（「关于」里点版本号跳 Releases）。 */
                @android.webkit.JavascriptInterface
                fun openUrl(url: String) {
                    if (url.isBlank() || !url.startsWith("http")) return
                    runOnUiThread {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                        } catch (e: Exception) {
                            android.util.Log.w("AnkeWeb", "openUrl failed: " + e.message)
                        }
                    }
                }

                /** 网页主题变了告诉原生一声，alert/confirm/prompt 才能用对配色。 */
                @android.webkit.JavascriptInterface
                fun setUiTheme(dark: Boolean, bgHex: String) {
                    uiDark = dark
                    val color = try {
                        Color.parseColor(bgHex)
                    } catch (e: Exception) {
                        Color.parseColor(if (dark) BG_DARK else BG_LIGHT)
                    }
                    runOnUiThread { applyThemeChrome(dark, color) }
                }
            },
            "AnkeNative",
        )

        applyThemeChrome(uiDark)

        container.setOnApplyWindowInsetsListener { v, insets ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars() or
                        android.view.WindowInsets.Type.displayCutout(),
                )
                // targetSdk 35 强制 edge-to-edge 后，adjustResize 只把 IME insets 给你，
                // 必须自己把底部弹层顶起来，否则键盘会盖住输入框/保存按钮。
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, maxOf(b.bottom, ime.bottom))
                Log.d("AnkeInsets", "systemBars=${b.left},${b.top},${b.right},${b.bottom},ime=${ime.bottom}")
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
                )
            }
            insets
        }
        container.requestApplyInsets()

        // 首次启动放一本演示安科，免得书架空着没法看排版
        try {
            Store.init(this)
            Demo.seedIfEmpty()
        } catch (e: Exception) {
            // 演示书失败不影响使用
        }

        // 字体缩放/进程回收等导致 Activity 重建时，从已保存的阅读 URL（含 #/b/<id>/<ch>）恢复；
        // 以前无论 source 都回 index，用户会被丢回书架。
        val startUrl = savedInstanceState?.getString(STATE_URL)
            ?.takeIf { it.startsWith("https://$HOST/") }
            ?: "https://$HOST/index.html"
        web.loadUrl(startUrl)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::web.isInitialized) {
            val u = web.url
            if (u != null && u.startsWith("https://$HOST/")) outState.putString(STATE_URL, u)
        }
        super.onSaveInstanceState(outState)
    }

    /** shouldInterceptRequest 拿不到请求体，POST 用 URL 里的 body 参数兜底（见 web/app.js 的 bridge）。 */
    private fun readBody(request: WebResourceRequest): String {
        val uri = request.url
        return uri.getQueryParameter("__body") ?: ""
    }

    override fun onPause() {
        // 退回桌面/锁屏时 HTML5 BGM 不会自己停；这里没有通知栏控制，继续响会像幽灵播放。
        if (::web.isInitialized) {
            web.evaluateJavascript(
                "document.querySelectorAll('audio').forEach(function(a){if(!a.paused)a.pause()})",
                null,
            )
        }
        super.onPause()
    }

    override fun onDestroy() {
        // 原先没 destroy：反复退出/重进会积累 WebView 原生资源，也对 Activity 的 JavascriptInterface 留有引用。
        if (::web.isInitialized) {
            web.stopLoading()
            web.destroy()
        }
        super.onDestroy()
    }

    @Deprecated("WebView 自己的历史栈，含 pushState 产生的同文档导航")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    @Deprecated("没有 androidx，用旧的 result 回调")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_LOGIN && resultCode == RESULT_OK) {
            web.evaluateJavascript("window.__ankeOnLogin && window.__ankeOnLogin()", null)
        }
    }

    companion object {
        const val HOST = "anke.local"
        private const val REQ_LOGIN = 1001
        private const val STATE_URL = "anke.current_url"

        /** 状态栏/导航栏底色，和 web 里两套主题的 --bg 对齐。 */
        private const val BG_LIGHT = "#F7F5F1"
        private const val BG_DARK = "#141518"
    }
}
