package com.orbit.drive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat

/**
 * Watches the media volume, whatever changed it (steering wheel, the unit's buttons, our bar),
 * and shows "11 / 20": inside Orbit by the interface, over other apps by [VolumeOsd].
 */
object VolumeWatcher {
    private val ui = Handler(Looper.getMainLooper())
    private var started = false
    private var last = -1

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        last = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        Hub.js("window.setVolume&&setVolume($last,${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)},true)")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { check(app) }
        }
        try {
            ContextCompat.registerReceiver(app, receiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) {
        }
        // some units change the volume without the broadcast: a light poll catches those too
        val poll = object : Runnable {
            override fun run() {
                check(app)
                ui.postDelayed(this, 400)
            }
        }
        ui.postDelayed(poll, 400)
    }

    private fun check(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val v = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (v == last) return
        last = v
        report(ctx, v, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    }

    fun report(ctx: Context, v: Int, max: Int) {
        if (Hub.mainVisible) {
            Hub.jsMain("window.setVolume&&setVolume($v,$max)")
        } else {
            Hub.jsMain("window.setVolume&&setVolume($v,$max,true)")
            VolumeOsd.show(ctx, v, max)
        }
    }

    /** Tells the interface the current volume without showing the indicator (on start). */
    fun pushQuiet(ctx: Context) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        Hub.js("window.setVolume&&setVolume(${am.getStreamVolume(AudioManager.STREAM_MUSIC)},${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)},true)")
    }

    fun step(ctx: Context, d: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (d > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
        check(ctx)
    }
}

/** The volume indicator drawn over Waze and other apps, in the Orbit style. */
object VolumeOsd {
    private var view: OsdView? = null
    private val ui = Handler(Looper.getMainLooper())
    private val hideRun = Runnable { hide() }

    fun show(ctx: Context, v: Int, max: Int) {
        val app = ctx.applicationContext
        if (!Settings.canDrawOverlays(app)) return
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val s = app.resources.displayMetrics.widthPixels / 1280f
        var w = view
        if (w == null) {
            w = OsdView(app, s)
            val lp = WindowManager.LayoutParams(
                (460 * s).toInt(), (140 * s).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            lp.y = (90 * s).toInt()
            try {
                wm.addView(w, lp)
            } catch (e: Exception) {
                return
            }
            view = w
            w.alpha = 0f
            w.scaleX = .94f
            w.scaleY = .94f
        }
        w.set(v, max, Prefs.get(app).getString("cfg_accent", "255,42,64") ?: "255,42,64", Prefs.get(app).getString("lang", "he") != "en")
        w.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start()
        ui.removeCallbacks(hideRun)
        ui.postDelayed(hideRun, 1800)
    }

    private fun hide() {
        val w = view ?: return
        w.animate().alpha(0f).scaleX(.94f).scaleY(.94f).setDuration(220).withEndAction {
            try {
                (w.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(w)
            } catch (e: Exception) {
            }
            if (view === w) view = null
        }.start()
    }

    private class OsdView(ctx: Context, private val s: Float) : View(ctx) {
        private var v = 0
        private var max = 20
        private var accent = Color.rgb(255, 42, 64)
        private var light = Color.rgb(255, 170, 150)
        private var he = true
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()

        fun set(v: Int, max: Int, rgb: String, he: Boolean) {
            this.v = v
            this.max = maxOf(1, max)
            this.he = he
            val c = rgb.trim('"').split(",").mapNotNull { it.trim().toIntOrNull() }
            if (c.size == 3) {
                accent = Color.rgb(c[0], c[1], c[2])
                light = Color.rgb(c[0] + (255 - c[0]) * 6 / 10, c[1] + (255 - c[1]) * 6 / 10, c[2] + (255 - c[2]) * 6 / 10)
            }
            invalidate()
        }

        override fun onDraw(cv: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            // card
            r.set(2 * s, 2 * s, w - 2 * s, h - 2 * s)
            p.style = Paint.Style.FILL
            p.color = Color.argb(235, 12, 14, 19)
            cv.drawRoundRect(r, 30 * s, 30 * s, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.5f * s
            p.color = Color.argb(140, Color.red(accent), Color.green(accent), Color.blue(accent))
            cv.drawRoundRect(r, 30 * s, 30 * s, p)

            // speaker icon
            val ix = if (he) w - 66 * s else 26 * s
            val iy = 34 * s
            val path = Path().apply {
                moveTo(ix, iy + 12 * s); lineTo(ix + 10 * s, iy + 12 * s); lineTo(ix + 22 * s, iy + 2 * s)
                lineTo(ix + 22 * s, iy + 38 * s); lineTo(ix + 10 * s, iy + 28 * s); lineTo(ix, iy + 28 * s); close()
            }
            p.style = Paint.Style.STROKE
            p.strokeWidth = 2.6f * s
            p.strokeJoin = Paint.Join.ROUND
            p.strokeCap = Paint.Cap.ROUND
            p.color = Color.WHITE
            cv.drawPath(path, p)
            cv.drawLine(ix + 28 * s, iy + 20 * s, ix + 40 * s, iy + 20 * s, p)
            if (v > 0) cv.drawLine(ix + 34 * s, iy + 14 * s, ix + 34 * s, iy + 26 * s, p)

            // label
            p.style = Paint.Style.FILL
            p.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            p.textSize = 20 * s
            p.color = Color.rgb(207, 211, 218)
            val label = if (v == 0) (if (he) "מושתק" else "Muted") else (if (he) "עוצמת קול" else "Volume")
            p.textAlign = if (he) Paint.Align.RIGHT else Paint.Align.LEFT
            cv.drawText(label, if (he) w - 82 * s else 82 * s, 62 * s, p)

            // "11 / 20"
            p.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            val numX = if (he) 26 * s else w - 26 * s
            p.textAlign = if (he) Paint.Align.LEFT else Paint.Align.RIGHT
            val big = v.toString()
            val small = " / $max"
            p.textSize = 22 * s
            val smallW = p.measureText(small)
            p.textSize = 52 * s
            val bigW = p.measureText(big)
            val start = if (he) numX else numX - bigW - smallW
            p.textAlign = Paint.Align.LEFT
            p.color = if (v == 0) Color.rgb(255, 107, 107) else Color.WHITE
            cv.drawText(big, start, 74 * s, p)
            p.textSize = 22 * s
            p.color = Color.rgb(141, 147, 157)
            cv.drawText(small, start + bigW, 74 * s, p)

            // segments
            val n = minOf(max, 40)
            val lit = Math.round(v.toFloat() / max * n)
            val gap = 4 * s
            val left = 26 * s
            val segW = (w - 52 * s - gap * (n - 1)) / n
            for (i in 0 until n) {
                val x = left + i * (segW + gap)
                r.set(x, 98 * s, x + segW, 114 * s)
                p.color = when {
                    i == lit - 1 -> light
                    i < lit -> accent
                    else -> Color.argb(26, 255, 255, 255)
                }
                cv.drawRoundRect(r, 4 * s, 4 * s, p)
            }
        }
    }
}

