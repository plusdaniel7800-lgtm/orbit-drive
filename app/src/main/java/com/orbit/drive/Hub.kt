package com.orbit.drive

import android.app.Activity
import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import org.json.JSONObject
import java.lang.ref.WeakReference

/** Shared state: the web views (home screen, the bar over other apps, the half beside Waze) and the latest car data. */
object Hub {
    var main: WebView? = null
    var overlay: WebView? = null
    var half: WebView? = null
    var activity: WeakReference<Activity>? = null
    var lastSpeed = 0.0
    var lastNow: String? = null
    var lastLoc: Location? = null
    /** The home screen is in front and can be touched. */
    var mainFront = false
    /** The home screen is on the display; halfOn: Orbit's half beside the navigation app is. */
    @Volatile var mainOn = false
    @Volatile var halfOn = false
    val mainVisible get() = mainFront || halfOn
    /** Orbit itself opened a settings screen (Wi-Fi, Bluetooth, approvals): no bar over it. */
    @Volatile var ownSettingsOpen = false
        set(v) { field = v; if (v) ownSettingsAt = android.os.SystemClock.elapsedRealtime() }
    private var ownSettingsAt = 0L
    /** How long ago that was; -1 when none is open. */
    fun settingsAge(): Long = if (ownSettingsOpen) android.os.SystemClock.elapsedRealtime() - ownSettingsAt else -1L
    /** Orbit has the display: its home screen (also under a small system question), its half, or it is dividing the screen right now. */
    val mainStarted get() = mainOn || halfOn || Half.entering
    private val ui = Handler(Looper.getMainLooper())

    /** Runs JavaScript in all screens. */
    fun js(code: String) {
        ui.post {
            main?.evaluateJavascript(code, null)
            overlay?.evaluateJavascript(code, null)
            half?.evaluateJavascript(code, null)
        }
    }

    /** Runs JavaScript on the home screen and on Orbit's half beside the navigation app. */
    fun jsMain(code: String) {
        ui.post {
            main?.evaluateJavascript(code, null)
            half?.evaluateJavascript(code, null)
        }
    }

    /** Runs JavaScript on the full home screen only. */
    fun jsHome(code: String) {
        ui.post { main?.evaluateJavascript(code, null) }
    }

    /** Runs JavaScript on Orbit's half beside the navigation app only. */
    fun jsHalf(code: String) {
        ui.post { half?.evaluateJavascript(code, null) }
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
