package com.anke.reader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 应用内 NGA 登录：一个 WebView 打开 bbs.nga.cn，登录完成后从 CookieManager
 * 抠出 ngaPassportUid / ngaPassportCid 写进配置，然后清掉 WebView 的会话。
 * 对应 anke-shelf 的 ui/download/NgaLoginDialog.kt。
 */
class LoginActivity : Activity() {

    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        CookieManager.getInstance().setAcceptCookie(true)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F7F5F1"))
        }

        // 顶栏：取消 / 标题 / 完成
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        val cancel = TextView(this).apply {
            text = "取消"
            textSize = 15f
            setTextColor(Color.parseColor("#4A4642"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            text = "登录 NGA"
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#1E1C19"))
        }
        val done = TextView(this).apply {
            text = "完成"
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#A8563A"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { extractAndFinish() }
        }
        bar.addView(cancel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        bar.addView(done, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.setSupportMultipleWindows(true)
            settings.javaScriptCanOpenWindowsAutomatically = true
            // NGA 的登录浮层里有 http 资源/表单，WebView 默认会把混合内容拦掉，表现为一片空白
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    // 诊断：把页面上的输入框列出来（登录页是自定义控件，先看清楚再说）
                    val js = "(function(){function dump(doc){if(!doc)return 'no-doc';" +
                        "return [].map.call(doc.querySelectorAll('input'),function(i){var r=i.getBoundingClientRect();" +
                        "return i.type+'|'+i.name+'|'+i.id+'|'+(i.placeholder||'')+'|'+Math.round(r.top)+','+Math.round(r.left)+','+Math.round(r.width)});}" +
                        "var out={url:location.href,top:dump(document)};" +
                        "var f=document.getElementById('iff');" +
                        "if(f&&f.contentWindow&&f.contentWindow.document){out.iframe=f.contentWindow.location.href;out.inner=dump(f.contentWindow.document);}" +
                        "return JSON.stringify(out);})()"
                    view.evaluateJavascript(js) { s -> android.util.Log.d("AnkeLoginPage", s) }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: android.webkit.ConsoleMessage): Boolean {
                    android.util.Log.d("AnkeLoginJS", "${msg.message()} @${msg.lineNumber()}")
                    return true
                }
            }
        }
        // NGA 的登录浮层是 iframe，第三方（同域但不同目录）Cookie 也要放行
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)

        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val b = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars() or
                        android.view.WindowInsets.Type.displayCutout(),
                )
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
                v.setPadding(b.left, b.top, b.right, maxOf(b.bottom, ime.bottom))
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
                )
            }
            insets
        }
        root.requestApplyInsets()

        // 直接请求登录浮层用的那个 iframe 页面（首页浮层在 WebView 里高度塌成 0）
        web.loadUrl("https://bbs.nga.cn/nuke.php?__lib=login&__act=account&login")
    }

    /** 读 Cookie → 解析 uid/cid → 落盘 → 清会话。 */
    private fun extractAndFinish() {
        val cm = CookieManager.getInstance()
        // NGA 的 Cookie 可能落在不同域名上，几个都读一遍再合并
        val hosts = listOf(
            "https://bbs.nga.cn",
            "https://nga.178.com",
            "https://bbs.ngacn.cc",
        )
        val merged = hosts.mapNotNull { cm.getCookie(it) }.joinToString("; ")
        val (uid, cid) = Store.parseCookie(merged)
        if (uid.isBlank() || cid.isBlank()) {
            val names = merged.split(';')
                .map { it.substringBefore('=').trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(10)
            val detail = if (names.isEmpty()) {
                "WebView 里一个 Cookie 都没有：可能还没登录成功。"
            } else {
                "找到的 Cookie：${names.joinToString("、")}\n（缺少${if (uid.isBlank()) " ngaPassportUid" else ""}${if (cid.isBlank()) " ngaPassportCid" else ""}）"
            }
            AlertDialog.Builder(this)
                .setTitle("没找到完整的登录 Cookie")
                .setMessage("$detail\n\n请确认网页右上角已经显示你的昵称，再点「完成」。")
                .setPositiveButton("好") { d, _ -> d.dismiss() }
                .show()
            return
        }
        val cur = Store.loadConfig()
        Store.saveConfig(cur.copy(uid = uid, cid = cid))
        cm.removeAllCookies(null)
        cm.flush()
        setResult(RESULT_OK)
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::web.isInitialized) {
            web.destroy()
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
