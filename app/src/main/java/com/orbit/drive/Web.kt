package com.orbit.drive

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import java.io.File

/** Loads the interface (index.html) from the app, or the newer copy downloaded by the updater. */
object Web {
    private const val HOST = "https://appassets.androidplatform.net"

    fun webDir(ctx: Context): File = File(ctx.filesDir, "web").apply { mkdirs() }

    fun bundledVersion(ctx: Context): Int = try {
        ctx.assets.open("web/version.txt").bufferedReader().use { it.readText().trim().toInt() }
    } catch (e: Exception) {
        0
    }

    fun startUrl(ctx: Context): String {
        val local = File(webDir(ctx), "index.html")
        val downloaded = Prefs.get(ctx).getInt("webVersion", 0)
        return if (local.exists() && downloaded > bundledVersion(ctx)) "$HOST/files/index.html"
        else "$HOST/assets/web/index.html"
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun setup(ctx: Context, web: WebView, bridge: Bridge, transparent: Boolean, onReady: () -> Unit) {
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(ctx))
            .addPathHandler("/files/", WebViewAssetLoader.InternalStoragePathHandler(ctx, webDir(ctx)))
            .build()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            textZoom = 100
            useWideViewPort = true
            loadWithOverviewMode = true
            allowFileAccess = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        web.setBackgroundColor(if (transparent) Color.TRANSPARENT else Color.BLACK)
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.overScrollMode = WebView.OVER_SCROLL_NEVER
        web.addJavascriptInterface(bridge, "CarNative")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !request.url.toString().startsWith(HOST)

            override fun onPageFinished(view: WebView, url: String) {
                onReady()
            }
        }
        web.webChromeClient = WebChromeClient()
    }
}
