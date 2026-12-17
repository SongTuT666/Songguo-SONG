package com.songguomusic.app.ui.screens.plugins

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.songguomusic.app.WindowRefreshRateController
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Login pages use a separate process/profile, with a fresh cookie jar for each plugin login. */
class PluginSignInActivity : Activity() {
    private var view: WebView? = null
    private val refreshRateController by lazy { WindowRefreshRateController(window) }
    private val handler = Handler(Looper.getMainLooper())
    private var returning = false
    private var pollingStarted = false
    private var cookieUrl = ""
    private var requiredCookies = emptyList<String>()
    private val poll = object : Runnable {
        override fun run() {
            if (returning) return
            val cookie = CookieManager.getInstance().getCookie(cookieUrl).orEmpty()
            val names = cookie.split(';').map { it.trim().substringBefore('=') }.toSet()
            if (requiredCookies.isNotEmpty() && requiredCookies.all { it in names }) complete(cookie)
            else handler.postDelayed(this, 600)
        }
    }

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_PLUGIN_ID).orEmpty()
        if (Build.VERSION.SDK_INT < 28 || !Regex("[A-Za-z0-9._-]{1,100}").matches(id)) { finish(); return }
        if (!profileInitialized) {
            WebView.setDataDirectorySuffix("song-plugin-login")
            profileInitialized = true
        }
        val options = runCatching { Json.parseToJsonElement(intent.getStringExtra(EXTRA_OPTIONS).orEmpty()).jsonObject }.getOrNull()
        val url = (options?.get("url") as? JsonPrimitive)?.contentOrNull.orEmpty()
        cookieUrl = (options?.get("cookiesOf") as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (url.toHttpUrlOrNull()?.isHttps != true || cookieUrl.toHttpUrlOrNull()?.isHttps != true) { finish(); return }
        requiredCookies = (options?.get("until") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
            .orEmpty()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            fitsSystemWindows = true
        }
        val label = TextView(this).apply {
            text = "登录 ${url.toHttpUrlOrNull()?.host}"
            setTextColor(Color.BLACK)
            setPadding(24, 20, 24, 12)
        }
        layout.addView(label)
        val browser = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            (options?.get("userAgent") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { settings.userAgentString = it }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(web: WebView?, request: android.webkit.WebResourceRequest?): Boolean =
                    request?.url?.scheme !in setOf("https", "http")
            }
        }
        view = browser
        CookieManager.getInstance().setAcceptCookie(true)
        layout.addView(browser, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        layout.addView(Button(this).apply {
            text = "取消登录"
            setOnClickListener { setResult(RESULT_CANCELED); finish() }
        })
        setContentView(layout)
        CookieManager.getInstance().removeAllCookies {
            if (!returning) {
                CookieManager.getInstance().flush()
                browser.loadUrl(url)
                pollingStarted = true
                handler.removeCallbacks(poll)
                handler.postDelayed(poll, 600)
            }
        }
    }

    private fun complete(cookie: String) {
        if (returning) return
        returning = true
        CookieManager.getInstance().flush()
        setResult(RESULT_OK, android.content.Intent().putExtra(RESULT_COOKIE, cookie))
        finish()
    }

    override fun onResume() {
        super.onResume()
        refreshRateController.start()
        if (pollingStarted && !returning) {
            handler.removeCallbacks(poll)
            handler.postDelayed(poll, 600)
        }
    }

    override fun onPause() {
        handler.removeCallbacks(poll)
        refreshRateController.stop()
        super.onPause()
    }

    override fun onDestroy() {
        returning = true
        pollingStarted = false
        handler.removeCallbacks(poll)
        view?.let { browser ->
            browser.stopLoading()
            (browser.parent as? ViewGroup)?.removeView(browser)
            browser.destroy()
        }
        view = null
        super.onDestroy()
    }

    companion object {
        private var profileInitialized = false
        const val EXTRA_PLUGIN_ID = "song.plugin.id"
        const val EXTRA_OPTIONS = "song.plugin.login.options"
        const val RESULT_COOKIE = "song.plugin.login.cookie"
    }
}
