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
    /** Orbit itself opened a settings screen (Wi-Fi, Bluetooth, approvals): no bar over it. */
    @Volatile var ownSettingsOpen = false
        set(v) { field = v; if (v) ownSettingsAt = android.os.SystemClock.elapsedRealtime() }
    private var ownSettingsAt = 0L
    /** How long ago that was; -1 when none is open. */
    fun settingsAge(): Long = if (ownSettingsOpen) android.os.SystemClock.elapsedRealtime() - ownSettingsAt else -1L
    /** Orbit's own screen is in front (also under a small system question). */
    @Volatile var mainStarted = false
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
        ui.post { main?.let { loadMain(it) } }
    }

    /** Set by the interface (CarNative.bootOk) once it has started without errors. */
    @Volatile var booted = false

    /**
     * Loads the home screen. A downloaded design gets 15 seconds to report that it started;
     * if it does not (broken update), it is marked bad and the design built into the app is loaded instead,
     * so the car never ends up with a black home screen.
     */
    fun loadMain(web: WebView) {
        val ctx = web.context
        val url = Web.startUrl(ctx)
        booted = false
        web.loadUrl(url)
        if (url.contains("/files/")) {
            val version = Prefs.get(ctx).getInt("webVersion", 0)
            ui.postDelayed({
                if (!booted && main === web) {
                    Prefs.get(ctx).edit().putInt("badWeb", version).apply()
                    Errors.add(ctx, "design $version did not start, back to the built-in design")
                    booted = false
                    web.loadUrl(Web.bundledUrl())
                }
            }, 15000)
        }
    }
}

object Prefs {
    fun get(ctx: Context) = ctx.getSharedPreferences("orbit", Context.MODE_PRIVATE)
}
