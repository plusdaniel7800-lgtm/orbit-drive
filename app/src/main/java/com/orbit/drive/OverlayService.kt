package com.orbit.drive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.webkit.WebView
import androidx.core.content.ContextCompat

/** The Orbit bar that sits over Waze, CarPlay and every other app. */
class OverlayService : Service() {
    companion object {
        private var inst: OverlayService? = null
        /** Whether the bar should be up right now; checked again when the service actually starts. */
        @Volatile var wanted = false

        fun show(ctx: Context) {
            wanted = true
            if (inst != null) return
            if (!Settings.canDrawOverlays(ctx)) {
                askOnce(ctx); return
            }
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, OverlayService::class.java))
            } catch (e: Exception) {
                Errors.add(ctx, "bar start: " + e.message)
            }
        }

        fun hide() {
            wanted = false
            inst?.stopSelf()
        }

        fun resize(mini: Boolean) {
            inst?.setMini(mini)
        }

        private fun askOnce(ctx: Context) {
            val p = Prefs.get(ctx)
            if (p.getBoolean("askedOverlay", false)) return
            p.edit().putBoolean("askedOverlay", true).apply()
            Launcher.start(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)))
        }
    }

    private var web: WebView? = null
    private var wm: WindowManager? = null
    private var lp: WindowManager.LayoutParams? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        inst = this
        startForeground(7, notification())
        // Orbit came back to the front before the service got going: no bar
        if (!wanted) {
            stopSelf()
            return
        }
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = w
        val dm = resources.displayMetrics
        val s = dm.widthPixels / 1280f
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            (84 * s).toInt(),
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
        val cssWidth = (dm.widthPixels / dm.density).toInt()
        v.loadUrl(Web.startUrl(this) + "?dock&w=$cssWidth")
        try {
            w.addView(v, params)
            Hub.overlay = v
            Prefs.get(this).edit().putLong("barShownAt", System.currentTimeMillis()).apply()
        } catch (e: Exception) {
            Errors.add(this, "bar: " + e.message)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    fun setMini(mini: Boolean) {
        val dm = resources.displayMetrics
        val s = dm.widthPixels / 1280f
        val p = lp ?: return
        p.width = if (mini) (420 * s).toInt() else WindowManager.LayoutParams.MATCH_PARENT
        p.height = ((if (mini) 100 else 84) * s).toInt()
        web?.let { v -> try { wm?.updateViewLayout(v, p) } catch (e: Exception) {} }
    }

    override fun onDestroy() {
        web?.let { v ->
            try { wm?.removeView(v) } catch (e: Exception) {}
            if (Hub.overlay === v) Hub.overlay = null
            v.destroy()
        }
        web = null
        inst = null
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
