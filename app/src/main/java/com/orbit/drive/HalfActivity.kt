package com.orbit.drive

import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Orbit's half of the screen, beside the navigation app (Half.kt). The home screen itself cannot be in a split, so this is a screen of its own. */
class HalfActivity : ComponentActivity() {
    companion object {
        var inst: HalfActivity? = null
            private set
    }

    private var web: WebView? = null
    var started = false
        private set
    private val ui = Handler(Looper.getMainLooper())

    /** Alone on the screen, and not on the way in: the full home screen takes over. */
    private val alone = Runnable { if (started && !isInMultiWindowMode) Half.alone(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android brought it back by itself after closing Orbit: only the home screen starts Orbit properly
        if (!Half.entering || Hub.activity?.get() == null) { finishAndRemoveTask(); return }
        inst = this
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val v = WebView(this)
        web = v
        setContentView(v)
        hideBars()
        Hub.half = v
        Web.setup(this, v, Bridge(this), false) {
            Hub.lastNow?.let { now -> v.evaluateJavascript("window.setNowPlaying&&setNowPlaying($now)", null) }
            v.evaluateJavascript("window.setSpeed&&setSpeed(${Hub.lastSpeed})", null)
            (Hub.activity?.get() as? MainActivity)?.fillHalf()
        }
        v.loadUrl(Web.startUrl(this) + "?half")
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { Hub.jsHalf("window.leaveApp&&leaveApp();window.openCC&&openCC(false)") }
        })
    }

    override fun onStart() {
        super.onStart()
        started = true
        if (inst === this) Hub.halfOn = true
    }

    override fun onResume() {
        super.onResume()
        hideBars()
        if (!Half.leaving) OverlayService.hide()
        look()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        look()
    }

    private fun look() {
        ui.removeCallbacks(alone)
        ui.postDelayed(alone, 1500)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    override fun onStop() {
        super.onStop()
        started = false
        ui.removeCallbacks(alone)
        if (inst !== this) return
        Hub.halfOn = false
        val awake = (getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive
        if (awake) Half.gone()
        // another app took the screen: the bar goes over it, unless Orbit itself is already back
        ui.postDelayed({
            if (!Hub.mainStarted && Rules.barAllowed(Hub.ownSettingsOpen, awake, false)) OverlayService.show(applicationContext)
        }, 700)
    }

    private fun hideBars() {
        val c = WindowInsetsControllerCompat(window, window.decorView)
        c.hide(WindowInsetsCompat.Type.systemBars())
        c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onDestroy() {
        if (inst === this) { inst = null; Hub.halfOn = false }
        web?.let { v ->
            if (Hub.half === v) Hub.half = null
            v.destroy()
        }
        web = null
        super.onDestroy()
    }
}
