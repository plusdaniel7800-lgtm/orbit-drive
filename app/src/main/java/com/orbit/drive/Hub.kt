package com.orbit.drive

import android.app.Activity
import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import org.json.JSONObject
import java.lang.ref.WeakReference

/** Shared state: the two web views (home screen and the bar over other apps) and the latest car data. */
object Hub {
    var main: WebView? = null
    var overlay: WebView? = null
    var activity: WeakReference<Activity>? = null
    var lastSpeed = 0.0
    var lastNow: String? = null
    var lastLoc: Location? = null
    var mainVisible = false
    private val ui = Handler(Looper.getMainLooper())

    /** Runs JavaScript in both screens. */
    fun js(code: String) {
        ui.post {
            main?.evaluateJavascript(code, null)
            overlay?.evaluateJavascript(code, null)
        }
    }

    /** Runs JavaScript on the home screen only. */
    fun jsMain(code: String) {
        ui.post { main?.evaluateJavascript(code, null) }
    }

    fun toast(msg: String) = jsMain("window.toast&&toast(${JSONObject.quote(msg)})")

    fun reload() {
        ui.post { main?.let { it.loadUrl(Web.startUrl(it.context)) } }
    }
}

object Prefs {
    fun get(ctx: Context) = ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE)
}
