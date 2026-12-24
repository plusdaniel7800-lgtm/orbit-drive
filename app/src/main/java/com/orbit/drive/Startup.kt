package com.orbit.drive

import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Brings Orbit to the front when the car starts. These units mostly sleep instead of booting, and their own home screen then comes
 * up on top, often a few seconds late; so every sign of a start counts, and Orbit comes back until it has really stayed in front.
 */
object Startup {
    /** The ignition came on, as this family of units says it. */
    private val ACC_ON = listOf("com.unisound.intent.action.ACC_ON", "com.android.action_acc_on", "com.qf.action.ACC_ON")

    private lateinit var app: Context
    private var started = false
    private val ui = Handler(Looper.getMainLooper())

    private var offAt = 0L
    private var offUp = 0L
    private var aliveAt = 0L
    private var boot = -1
    private var arrivedAt = -1L
    private var why = ""
    private var left = 0
    private var shown = 0
    private var waited = 0

    /** Listens for the car starting, as long as Orbit lives. Safe to call many times. Main thread. */
    fun start(ctx: Context) {
        if (started) return
        started = true
        app = ctx.applicationContext
        boot = try { Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1) } catch (e: Exception) { -1 }
        try {
            val f = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_SCREEN_OFF); ACC_ON.forEach { addAction(it) } }
            ContextCompat.registerReceiver(app, receiver, f, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) { Errors.add(app, "start watch: " + e.message) }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val now = SystemClock.elapsedRealtime()
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { offAt = now; offUp = SystemClock.uptimeMillis(); aliveAt = 0L }
                // a real stop, not a quick tap on the screen-off button
                Intent.ACTION_SCREEN_ON -> if (offAt > 0 && now - offAt >= 60_000L) arrive("מסך נדלק")
                else -> arrive("התנעה")
            }
        }
    }

    private fun slept() = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()

    private fun remember() = Prefs.get(app).edit().putInt("driveBoot", boot).putLong("driveSlept", slept()).apply()

    /** Looks whether the unit booted or slept since the last time; asked every few seconds and whenever Android starts a part of Orbit. */
    fun check(ctx: Context) {
        start(ctx)
        val p = Prefs.get(app)
        // for the unit check: how many seconds the unit keeps working after the screen went off
        val up = SystemClock.uptimeMillis()
        if (offUp > 0 && up - aliveAt >= 15_000L && !(app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive) {
            aliveAt = up
            p.edit().putLong("aliveAfterOff", (up - offUp) / 1000).apply()
        }
        if (Rules.newDrive(boot, p.getInt("driveBoot", -2), slept(), p.getLong("driveSlept", 0L))) arrive("המכשיר התעורר")
    }

    /** The car started: Orbit to the front, for the next half minute. Signs that come together count once. */
    fun arrive(reason: String) {
        remember()
        val now = SystemClock.elapsedRealtime()
        if (arrivedAt >= 0 && now - arrivedAt < 60_000L) return
        arrivedAt = now
        why = reason
        left = 10
        shown = 0
        waited = 0
        ui.removeCallbacks(step)
        step.run()
    }

    private val step = object : Runnable {
        override fun run() {
            // never over the reversing camera: wait, for up to 5 minutes
            if (Phone.reversing()) {
                if (++waited < 100) ui.postDelayed(this, 3000)
                return
            }
            if (Hub.mainStarted) {
                // in front for 12 seconds and more: the unit's own home screen has had its turn
                if (++shown >= 5) { note("נפתחה"); return }
            } else {
                shown = 0
                if (!open()) return
            }
            if (--left > 0) ui.postDelayed(this, 3000) else note(if (Hub.mainStarted) "נפתחה" else "לא הצליחה להישאר מקדימה")
        }
    }

    private fun open(): Boolean {
        // without this approval Android silently ignores an app that opens itself
        if (!Settings.canDrawOverlays(app) && !isHome(app)) { note("חסר אישור להופיע מעל אפליקציות"); return false }
        return try {
            // as the home screen when it is one: only then does Android leave a small window in front when Orbit is touched
            val i = Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(if (isHome(app)) i.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME) else i)
            true
        } catch (e: Exception) { Errors.add(app, "start: " + e.message); true }
    }

    private fun note(result: String) =
        Prefs.get(app).edit().putString("startLog", "${android.text.format.DateFormat.format("HH:mm dd/MM", System.currentTimeMillis())} · $why · $result").apply()

    /** The user opened an app: stop coming back to the front. */
    fun userLeft() = ui.removeCallbacks(step)

    // ---------- the unit's home screen ----------

    /** Which app the Home button opens now ("android" or empty: none chosen). */
    fun homeApp(ctx: Context): String = try {
        ctx.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName ?: ""
    } catch (e: Exception) { "" }

    fun isHome(ctx: Context): Boolean = homeApp(ctx) == ctx.packageName

    /** Asks to make Orbit the home screen: Android's own question, or its settings screen where there is none. */
    fun askHome(ctx: Context) {
        val a = Hub.activity?.get()
        if (Build.VERSION.SDK_INT >= 29 && a != null) try {
            val r = a.getSystemService(RoleManager::class.java)
            if (r != null && r.isRoleAvailable(RoleManager.ROLE_HOME) && !r.isRoleHeld(RoleManager.ROLE_HOME)) {
                Hub.ownSettingsOpen = true
                @Suppress("DEPRECATION") a.startActivityForResult(r.createRequestRoleIntent(RoleManager.ROLE_HOME), 41)
                return
            }
        } catch (e: Exception) { Errors.add(ctx, "home: " + e.message) }
        if (!Launcher.settings(ctx, Intent(Settings.ACTION_HOME_SETTINGS))) Launcher.settings(ctx, Intent(Settings.ACTION_SETTINGS))
    }
}