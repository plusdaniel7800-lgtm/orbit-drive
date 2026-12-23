package com.orbit.drive

import android.Manifest
import android.app.AppOpsManager
import android.app.WallpaperManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import org.json.JSONObject
import java.io.File

/**
 * Makes Orbit feel like the unit's own system without touching its firmware: Orbit gets its permissions once, the maker's home screen
 * no longer shows up on its own, and nothing of the maker's is removed or switched off. Everything here can be undone.
 */
object Takeover {
    private const val PORT = 5555
    @Volatile private var running = false

    fun secure(ctx: Context) = CarData.has(ctx, Manifest.permission.WRITE_SECURE_SETTINGS)

    @Suppress("DEPRECATION")
    fun usage(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager)
            .checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), ctx.packageName) == AppOpsManager.MODE_ALLOWED
    } catch (e: Exception) { false }

    /** Everything the one-time step gives is in place. */
    fun done(ctx: Context) = secure(ctx) && usage(ctx) && Settings.canDrawOverlays(ctx) && MediaListener.enabled(ctx) && Startup.isHome(ctx)

    /** The only commands Orbit ever sends, all about Orbit itself. */
    private fun commands(p: String): List<String> = listOf(
        Manifest.permission.WRITE_SECURE_SETTINGS, Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.CALL_PHONE
    ).map { "pm grant $p $it" } +
        listOf("SYSTEM_ALERT_WINDOW", "WRITE_SETTINGS", "GET_USAGE_STATS").map { "appops set $p $it allow" } +
        listOf(
            "cmd notification allow_listener $p/$p.MediaListener",
            "dumpsys deviceidle whitelist +$p",
            "cmd package set-home-activity $p/$p.MainActivity"
        ) +
        (if (Build.VERSION.SDK_INT >= 29) listOf("cmd role add-role-holder android.app.role.HOME $p") else emptyList())

    /** The one-time step, started by the user after opening the unit's debugging. The answer goes to the page (window.onTakeover). */
    fun run(ctx: Context) {
        if (running) return
        running = true
        val app = ctx.applicationContext
        tell("wait", "מתחבר. אם מופיעה שאלה על ניפוי באגים, אשר אותה")
        Thread {
            try {
                Adb(PORT, Adb.key(File(app.filesDir, "unit.key"))).use { adb ->
                    for (c in commands(app.packageName)) {
                        val r = try { adb.shell(c) } catch (e: java.net.SocketTimeoutException) { throw java.io.IOException("no answer: $c") }
                        if (r.contains("Exception") || r.contains("Error")) Errors.add(app, "$c: " + r.lineSequence().first().take(120))
                    }
                }
                Thread.sleep(1500)
                // the door that was opened for this is closed again
                val closed = secure(app) && try { Settings.Global.putInt(app.contentResolver, Settings.Global.ADB_ENABLED, 0) } catch (e: Exception) { false }
                if (done(app)) {
                    Prefs.get(app).edit().putBoolean("takeover", true).apply()
                    if (look(app)) wallpaper(app, true)
                    tell("ok", "הכול מאושר." + if (closed) " ניפוי הבאגים נסגר שוב" else " כבה את ניפוי הבאגים בהגדרות המכשיר")
                } else tell("part", "חסר עדיין: " + missing(app))
            } catch (e: Exception) {
                Errors.add(app, "takeover: " + e.message)
                tell("fail", when {
                    e is java.net.ConnectException -> "ניפוי הבאגים עוד סגור במכשיר. עבור על השלבים ונסה שוב"
                    e.message == "needs pairing" -> "המכשיר דורש חיבור בקוד. שלח לי את בדיקת המכשיר"
                    e is java.net.SocketTimeoutException || e.message == "not approved" -> "לא התקבל אישור על המסך. נסה שוב ואשר את השאלה"
                    else -> "לא הצליח. שלח לי את בדיקת המכשיר"
                })
            } finally {
                running = false
                (Hub.activity?.get() as? MainActivity)?.refreshState()
            }
        }.start()
    }

    fun missing(ctx: Context): String = listOfNotNull(
        "הגדרות מערכת".takeUnless { secure(ctx) }, "זיהוי מסך היצרן".takeUnless { usage(ctx) },
        "הופעה מעל אפליקציות".takeUnless { Settings.canDrawOverlays(ctx) }, "גישה להתראות".takeUnless { MediaListener.enabled(ctx) },
        "מסך הבית".takeUnless { Startup.isHome(ctx) }
    ).joinToString(", ")

    private fun tell(state: String, msg: String) = Hub.jsMain("window.onTakeover&&onTakeover('$state',${JSONObject.quote(msg)})")

    // ---------- one look ----------

    /** "One look" in the settings; on unless the user switched it off. */
    private fun look(ctx: Context) = Prefs.get(ctx).getString("cfg_oneLook", "true") != "false"

    fun oneLook(ctx: Context, on: Boolean) { if (Prefs.get(ctx).getBoolean("takeover", false)) Thread { wallpaper(ctx, on) }.start() }

    /** Between two apps the wallpaper flashes by: black, like Orbit, instead of the maker's picture. Off brings the maker's back. */
    private fun wallpaper(ctx: Context, black: Boolean) {
        try {
            val wm = WallpaperManager.getInstance(ctx)
            if (black) wm.setBitmap(Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }) else wm.clear()
        } catch (e: Exception) { Errors.add(ctx, "wallpaper: " + e.message) }
    }

    /** Hiding Android's own bars in every app works up to Android 10; later versions dropped it. A swipe from the edge still shows them. */
    fun canHideBars(ctx: Context) = Build.VERSION.SDK_INT <= 29 && secure(ctx)

    fun hideBars(ctx: Context, on: Boolean) {
        if (!canHideBars(ctx)) return
        try { Settings.Global.putString(ctx.contentResolver, "policy_control", if (on) "immersive.full=*:immersive.preconfirms=*" else "") }
        catch (e: Exception) { Errors.add(ctx, "bars: " + e.message) }
    }

    // ---------- the maker's home screen stays away ----------

    private val ui = Handler(Looper.getMainLooper())
    private var app: Context? = null
    private var front = ""
    private var allowed = ""
    private var stock: Set<String> = emptySet()
    private var ready = false
    private var readyAt = 0L
    private val returns = ArrayDeque<Long>()
    @Volatile var returned = 0
        private set

    /** Orbit itself opens this app because the user asked for it. */
    fun userOpened(pkg: String) { allowed = pkg }

    fun guard(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        ui.postDelayed(watchHome, 5000)
    }

    /** The reversing camera must be a thing Orbit can recognise here, or the guard does not work at all. */
    private fun knowsReverse(c: Context): Boolean = Errors.seenList(c, "reverseSeen").isNotEmpty() ||
        try { c.packageManager.getPackageInfo("com.tw.reverse", 0); true } catch (e: PackageManager.NameNotFoundException) { false }

    private val watchHome = object : Runnable {
        override fun run() {
            val c = app ?: return
            var wait = 3000L
            try {
                val now = android.os.SystemClock.elapsedRealtime()
                if (readyAt == 0L || now - readyAt > 30_000L) {
                    readyAt = now
                    stock = c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                        .map { it.activityInfo.packageName }.filter { it != c.packageName && it != "com.android.settings" }.toSet()
                    ready = look(c) && usage(c) && Startup.isHome(c) && Settings.canDrawOverlays(c) && knowsReverse(c)
                }
                val awake = (c.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
                if (Hub.mainStarted) { front = ""; allowed = "" }
                else if (ready && awake) {
                    wait = 1000L
                    seen(c)?.let { front = it }
                    if (front in stock && front != allowed && !Phone.reversing() && Rules.mayReturn(returns, now)) {
                        returns.addLast(now)
                        while (returns.size > 3) returns.removeFirst()
                        returned++
                        front = ""
                        c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            } catch (e: Exception) { Errors.add(c, "guard: " + e.message); wait = 30_000L }
            ui.postDelayed(this, wait)
        }
    }

    /** The app that came to the front in the last few seconds, or null when nothing changed. */
    private fun seen(c: Context): String? {
        val now = System.currentTimeMillis()
        val ev = (c.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).queryEvents(now - 3000, now) ?: return null
        val e = UsageEvents.Event()
        var last: String? = null
        @Suppress("DEPRECATION")
        while (ev.hasNextEvent()) { ev.getNextEvent(e); if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) last = e.packageName }
        return last
    }

    // ---------- the unit check ----------

    /** Whether the firmware is signed with Android's public example key. Only read, to know what this unit is. */
    @Suppress("DEPRECATION")
    fun signature(ctx: Context): String = try {
        val s = ctx.packageManager.getPackageInfo("android", PackageManager.GET_SIGNATURES).signatures!![0].toByteArray()
        val h = java.security.MessageDigest.getInstance("SHA-1").digest(s).joinToString("") { "%02X".format(it) }
        (if (h == "27196E386B875E76ADF700E7EA84E4C6EEE33DFA") "מפתח ציבורי" else "מפתח של היצרן") + " (${h.take(8)}) · ${Build.TAGS}"
    } catch (e: Exception) { "לא נקרא" }

    fun motion(ctx: Context): String {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as android.hardware.SensorManager
        return listOfNotNull(
            sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)?.let { "תאוצה (${it.name})" },
            sm.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE)?.let { "סיבוב (${it.name})" }
        ).joinToString(", ")
    }
}