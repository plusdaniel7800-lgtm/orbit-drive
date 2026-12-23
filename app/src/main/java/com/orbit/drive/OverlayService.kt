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
            // the reversing camera has the screen: the bar comes back by itself right after
            if (Phone.reversing()) return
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

        /** Starts the bar's service hidden: it keeps Orbit alive, so it hears the car start. */
        fun prepare(ctx: Context) {
            if (inst != null || !Settings.canDrawOverlays(ctx)) return
            try { ContextCompat.startForegroundService(ctx, Intent(ctx, OverlayService::class.java)) } catch (e: Exception) { Errors.add(ctx, "bar prepare: " + e.message) }
        }

        fun hide() {
            wanted = false
            inst?.conceal()
        }

        fun resize(mini: Boolean) {
            inst?.setMini(mini)
        }

        /** The bar's size or height was changed in the settings: apply it now. */
        fun refit() {
            inst?.refitNow()
        }

        /** Where the bar really is on the screen, for the unit check. */
        @Volatile var where = ""

        /** The bar's screen engine died: drop it; the next show() builds a fresh one. */
        fun restart() {
            inst?.stopSelf()
        }

        private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
        private var watching: Context? = null
        private var triedAt = 0L
        /** How many times the bar was missing and was put back, for the unit check. */
        @Volatile var rescued = 0

        /** Looks every 3 seconds whether the bar is where it should be. Safe to call many times. */
        fun watch(ctx: Context) {
            if (watching != null) return
            watching = ctx.applicationContext
            ticker.postDelayed(tick, 3000)
        }

        private val tick = object : Runnable {
            override fun run() {
                sync()
                watching?.let { Startup.check(it) }
                ticker.postDelayed(this, 3000)
            }
        }

        /** Puts the bar back when it is missing, and takes it away while the car reverses. Main thread only. */
        fun sync() {
            val ctx = watching ?: return
            try {
                if (Phone.reversing()) { triedAt = 0L; if (inst?.showing() == true) hide(); return }
                val awake = (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
                if (!Rules.barShouldShow(Hub.mainStarted, Hub.settingsAge(), awake, false)) return
                val now = android.os.SystemClock.elapsedRealtime()
                val s = inst
                if (s != null && s.showing()) return
                if (!Settings.canDrawOverlays(ctx) || (triedAt > 0 && now - triedAt < 10_000L)) return
                triedAt = now
                rescued++
                // the system took its window away: build a new one
                if (s != null && s.lost()) { s.stopSelf(); ticker.postDelayed({ if (!Hub.mainStarted) show(ctx) }, 1500) }
                else show(ctx)
            } catch (e: Exception) { Errors.add(ctx, "bar watch: " + e.message) }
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
    /** The bar's window. The page inside always keeps its full size and is only cut off when the bar is small: when the page itself
     *  was made narrow and wide again, Android zoomed it and the bar came back huge. */
    private var frame: android.widget.FrameLayout? = null
    private var wm: WindowManager? = null
    private var lp: WindowManager.LayoutParams? = null
    private var mini = false
    private val bornAt = android.os.SystemClock.elapsedRealtime()

    /** The bar's window is gone although the service lives (not in its first seconds, while it is being put up). */
    private fun lost(): Boolean = android.os.SystemClock.elapsedRealtime() - bornAt > 5000 && frame?.isAttachedToWindow != true
    private fun showing(): Boolean = !lost() && frame?.visibility == View.VISIBLE

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        inst = this
        MusicSources.start(this)
        startForeground(7, notification())
        Startup.start(this)
        Takeover.guard(this)
        watch(this)
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = w
        val box = box(false)
        val params = WindowManager.LayoutParams(
            box[0],
            box[1],
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        // measured from the left edge: the width the unit reports may be wrong, the left edge never is
        params.gravity = Gravity.BOTTOM or Gravity.LEFT
        params.y = lift()
        lp = params
        val v = WebView(this)
        web = v
        val f = android.widget.FrameLayout(this)
        f.layoutDirection = View.LAYOUT_DIRECTION_LTR
        f.addView(v, android.widget.FrameLayout.LayoutParams(screenW(), pageH(), Gravity.TOP or Gravity.LEFT))
        frame = f
        Web.setup(this, v, Bridge(this), true) {
            Hub.lastNow?.let { now -> v.evaluateJavascript("window.setNowPlaying&&setNowPlaying($now)", null) }
            v.evaluateJavascript("window.setSpeed&&setSpeed(${Hub.lastSpeed})", null)
            v.evaluateJavascript("window.dockFit&&dockFit(${screenW()},${pct()})", null)
        }
        // the width Orbit's own window measured on this screen; the page would see whatever the unit reports
        v.loadUrl(Web.startUrl(this) + "?dock&w=${screenW()}&pct=${pct()}")
        try {
            w.addView(f, params)
            Hub.overlay = v
        } catch (e: Exception) {
            Errors.add(this, "bar: " + e.message)
            stopSelf()
            return
        }
        // Orbit may have come back to the front while the service was starting
        if (wanted) reveal() else conceal()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // no intent: Android closed Orbit for memory and has now brought the bar back
        if (intent == null) sync()
        return START_STICKY
    }

    private fun screenW(): Int = Rules.screenWidth(Prefs.get(this).getInt("screenW", 0), resources.displayMetrics.widthPixels)
    private fun pct(): Int = Prefs.get(this).getString("cfg_dockPct", null)?.toDoubleOrNull()?.toInt()?.coerceIn(60, 130) ?: 100
    private fun box(small: Boolean): IntArray = Rules.barBox(screenW(), pct(), small)
    /** The page is as high as the small bar, the higher of the two sizes. */
    private fun pageH(): Int = maxOf(box(false)[1], box(true)[1])
    private val topway by lazy { MusicSources.twUtilPresent() }
    /** Android itself keeps this bar above the unit's strip (seen after the first layout). */
    private var liftedByAndroid = false
    private fun userLift(): Int? = Prefs.get(this).getString("cfg_dockLift", null)?.toDoubleOrNull()?.toInt()
    private fun lift(): Int = Rules.barLift(screenW(), userLift(), topway, liftedByAndroid)

    /** After the bar is on the screen: see where it landed. If Android already put it above the strip, do not raise it twice. */
    private val checkPlace = Runnable {
        val v = frame ?: return@Runnable
        val p = lp ?: return@Runnable
        if (v.visibility != View.VISIBLE || v.height == 0) return@Runnable
        val at = IntArray(2)
        v.getLocationOnScreen(at)
        val screenH = Prefs.get(this).getInt("screenH", 0)
        where = "${v.width}×${v.height} במקום ${at[0]},${at[1]} · מסך ${screenW()}×$screenH (המכשיר מדווח ${resources.displayMetrics.widthPixels}) · הרמה ${p.y}"
        if (userLift() == null && !liftedByAndroid && screenH > 0 && p.y > 0 && at[1] + v.height < screenH - p.y - 8) {
            liftedByAndroid = true
            place(mini)
        }
    }

    /** Puts the window in its place for the current size. */
    private fun place(small: Boolean) {
        val v = frame ?: return
        val p = lp ?: return
        keepPageSize()
        val b = box(small)
        p.width = b[0]
        p.height = b[1]
        // the small bar sits in the right corner
        p.x = if (small) screenW() - b[0] else 0
        p.y = lift()
        try { wm?.updateViewLayout(v, p) } catch (e: Exception) { Errors.add(this, "bar place: " + e.message) }
        v.removeCallbacks(checkPlace)
        v.postDelayed(checkPlace, 400)
    }

    /** Only a new screen width or bar size (settings) changes the page's own size; a new width loads it afresh, so no old zoom is left. */
    private fun keepPageSize() {
        val page = web ?: return
        val l = page.layoutParams ?: return
        val w = screenW()
        val h = pageH()
        if (l.width == w && l.height == h) return
        val wider = l.width != w
        l.width = w
        l.height = h
        page.layoutParams = l
        if (wider) page.post { page.loadUrl(Web.startUrl(this) + "?dock&w=$w&pct=${pct()}") }
    }

    private fun refitNow() {
        web?.evaluateJavascript("window.dockFit&&dockFit(${screenW()},${pct()})", null)
        place(mini)
    }

    /** Show the bar, always full width at first: the small size lasts only until the next app. */
    fun reveal() {
        val v = web ?: return
        val p = lp ?: return
        if (mini) {
            mini = false
            v.evaluateJavascript("window.dockFull&&dockFull()", null)
        }
        p.flags = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        v.onResume()
        frame?.visibility = View.VISIBLE
        refitNow()
        Prefs.get(this).edit().putLong("barShownAt", System.currentTimeMillis()).apply()
    }

    /** Hide the bar: it stops drawing and lets every touch through to the app below. */
    fun conceal() {
        val v = web ?: return
        val p = lp ?: return
        val f = frame ?: return
        f.visibility = View.GONE
        v.onPause()
        p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm?.updateViewLayout(f, p) } catch (e: Exception) {}
    }

    fun setMini(small: Boolean) {
        mini = small
        place(small)
    }

    /** The system is very short of memory and the bar is hidden: give its memory back. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL && !wanted) stopSelf()
    }

    override fun onDestroy() {
        frame?.let { f -> try { wm?.removeView(f) } catch (e: Exception) {} }
        frame = null
        web?.let { v ->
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
