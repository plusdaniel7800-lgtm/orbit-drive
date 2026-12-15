package com.orbit.drive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import androidx.core.content.ContextCompat

/**
 * The Orbit bar that sits over Waze, CarPlay and every other app.
 * It is loaded once and then only shown or hidden, so it appears at once instead of loading the whole design each time.
 */
class OverlayService : Service() {
    companion object {
        private var inst: OverlayService? = null
        /** Whether the bar should be up right now; checked again when the service actually starts. */
        @Volatile var wanted = false

        fun show(ctx: Context) {
            wanted = true
            inst?.let { it.reveal(); return }
            if (!Settings.canDrawOverlays(ctx)) {
                askAgain(ctx); return
            }
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, OverlayService::class.java))
            } catch (e: Exception) {
                Errors.add(ctx, "bar start: " + e.message)
            }
        }

        fun hide() {
            wanted = false
            inst?.conceal()
        }

        fun resize(mini: Boolean) {
            inst?.setMini(mini)
        }

        /** The bar's screen engine died: drop it; the next show() builds a fresh one. */
        fun restart() {
            inst?.stopSelf()
        }

        /** No approval to draw over apps: ask again, at most once an hour. */
        private fun askAgain(ctx: Context) {
            val p = Prefs.get(ctx)
            val now = System.currentTimeMillis()
            if (!Rules.mayAskAgain(now, p.getLong("askOverlayAt", 0L))) return
            p.edit().putLong("askOverlayAt", now).apply()
            Launcher.settings(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)))
        }
    }

    private var web: WebView? = null
    private var wm: WindowManager? = null
    private var lp: WindowManager.LayoutParams? = null
    private var mini = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        inst = this
        startForeground(7, notification())
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = w
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            barHeight(false),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        params.gravity = Gravity.BOTTOM or Gravity.END
        lp = params
        val v = WebView(this)
        web = v
        Web.setup(this, v, Bridge(this), true) {
            Hub.lastNow?.let { now -> v.evaluateJavascript("window.setNowPlaying&&setNowPlaying($now)", null) }
            v.evaluateJavascript("window.setSpeed&&setSpeed(${Hub.lastSpeed})", null)
        }
        // the page measures its own width (no width passed in: a wrong one put the bar on half the screen)
        v.loadUrl(Web.startUrl(this) + "?dock")
        try {
            w.addView(v, params)
            Hub.overlay = v
        } catch (e: Exception) {
            Errors.add(this, "bar: " + e.message)
            stopSelf()
            return
        }
        // Orbit may have come back to the front while the service was starting
        if (wanted) reveal() else conceal()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    private fun barHeight(small: Boolean): Int {
        val s = resources.displayMetrics.widthPixels / 1280f
        return ((if (small) 100 else 84) * s).toInt()
    }

    /** Show the bar, always full width at first: the small size lasts only until the next app. */
    fun reveal() {
        val v = web ?: return
        val p = lp ?: return
        if (mini) {
            mini = false
            v.evaluateJavascript("window.dockFull&&dockFull()", null)
        }
        p.width = WindowManager.LayoutParams.MATCH_PARENT
        p.height = barHeight(false)
        p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        v.onResume()
        v.visibility = View.VISIBLE
        try { wm?.updateViewLayout(v, p) } catch (e: Exception) { Errors.add(this, "bar show: " + e.message) }
        Prefs.get(this).edit().putLong("barShownAt", System.currentTimeMillis()).apply()
    }

    /** Hide the bar: it stops drawing and lets every touch through to the app below. */
    fun conceal() {
        val v = web ?: return
        val p = lp ?: return
        v.visibility = View.GONE
        v.onPause()
        p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm?.updateViewLayout(v, p) } catch (e: Exception) {}
    }

    fun setMini(small: Boolean) {
        val s = resources.displayMetrics.widthPixels / 1280f
        val p = lp ?: return
        mini = small
        p.width = if (small) (420 * s).toInt() else WindowManager.LayoutParams.MATCH_PARENT
        p.height = barHeight(small)
        web?.let { v -> try { wm?.updateViewLayout(v, p) } catch (e: Exception) {} }
    }

    /** The system is very short of memory and the bar is hidden: give its memory back. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL && !wanted) stopSelf()
    }

    override fun onDestroy() {
        web?.let { v ->
            try { wm?.removeView(v) } catch (e: Exception) {}
            if (Hub.overlay === v) Hub.overlay = null
            v.destroy()
        }
        web = null
        if (inst === this) inst = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel("bar", "Orbit bar", NotificationManager.IMPORTANCE_MIN))
        return Notification.Builder(this, "bar")
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("Orbit Drive")
            .setOngoing(true)
            .build()
    }
}
