package com.orbit.drive

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.webkit.WebChromeClient
import android.webkit.RenderProcessGoneDetail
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

    fun bundledUrl() = "$HOST/assets/web/index.html"

    fun startUrl(ctx: Context): String {
        val local = File(webDir(ctx), "index.html")
        val p = Prefs.get(ctx)
        val downloaded = p.getInt("webVersion", 0)
        // a downloaded design that failed to start once is never used again
        return if (local.exists() && downloaded > bundledVersion(ctx) && downloaded != p.getInt("badWeb", -1)) "$HOST/files/index.html"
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
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        web.setBackgroundColor(if (transparent) Color.TRANSPARENT else Color.BLACK)
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.overScrollMode = WebView.OVER_SCROLL_NEVER
        web.addJavascriptInterface(bridge, "CarNative")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                // the interface never loads anything from the internet; blocking it keeps CarNative away from strangers
                val u = request.url
                if (u.scheme == "data" || u.scheme == "blob") return null
                if (u.host != "appassets.androidplatform.net") return WebResourceResponse("text/plain", "utf-8", 403, "blocked", null, null)
                return loader.shouldInterceptRequest(u)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                Errors.add(view.context, "screen engine restarted (crash=${detail.didCrash()})")
                if (Hub.main === view) {
                    Hub.main = null
                    Hub.activity?.get()?.recreate()
                } else if (Hub.overlay === view) {
                    Hub.overlay = null
                    OverlayService.restart()
                } else if (Hub.half === view) {
                    Hub.half = null
                    HalfActivity.inst?.finishAndRemoveTask()
                }
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                view.destroy()
                return true
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                !request.url.toString().startsWith(HOST)

            override fun onPageFinished(view: WebView, url: String) {
                onReady()
            }
        }
        web.webChromeClient = WebChromeClient()
    }
}
