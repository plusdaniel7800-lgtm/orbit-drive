package com.orbit.drive

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings

/**
 * Half a screen for the navigation app and half for Orbit: Android's own split screen, the one the unit offers through its recent apps.
 * Orbit's home screen itself can never be in a split, so the half beside the navigation app is a screen of its own (HalfActivity).
 * Up to Android 12 only the system can divide the screen, asked by an accessibility service (SplitService); from 12L on an app may open
 * another one beside itself. Whether the unit really does it shows only when tried. Main thread only.
 */
object Half {
    /** Orbit is dividing the screen right now: for these few seconds the navigation app may cover everything. */
    @Volatile var entering = false
        private set
    /** Orbit itself is giving up the split, to open something on the whole screen. */
    var leaving = false
        private set
    private var token = 0
    /** A split may still be there from before: asking for one again would end it. */
    private var maybeSplit = false
    private var since = 0L
    private val lost = ArrayDeque<Long>()
    private val steps = StringBuilder()
    private val ui = Handler(Looper.getMainLooper())

    private fun direct() = Build.VERSION.SDK_INT >= 32

    fun on(ctx: Context) = Prefs.get(ctx).getString("cfg_navWin", "true") == "half"

    /** What the page is told: ready, access (the approval is missing), failed or none. */
    fun state(ctx: Context): String = Prefs.get(ctx).let {
        Rules.halfState(NavWindow.pkg(ctx) != null, direct(), service(ctx), it.getInt("halfFails", 0), it.getBoolean("halfWorked", false))
    }

    // ---------- the approval ----------

    private fun id(ctx: Context) = ComponentName(ctx, SplitService::class.java)
    private fun services(ctx: Context) = try { Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "" } catch (e: Exception) { "" }
    fun service(ctx: Context): Boolean = SplitService.inst != null || Rules.hasService(services(ctx), id(ctx).flattenToString(), id(ctx).flattenToShortString())

    /** With the one-time system approval Orbit switches on its own service, and only that one. */
    fun prepare(ctx: Context) {
        if (!on(ctx) || direct() || service(ctx) || !Takeover.secure(ctx)) return
        try {
            val cr = ctx.contentResolver
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, Rules.withService(services(ctx), id(ctx).flattenToString()))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        } catch (e: Exception) { Errors.add(ctx, "half: " + e.message) }
    }

    /** The user chose half a screen, or something else, in the settings. */
    fun switched(ctx: Context, on: Boolean) {
        lost.clear()
        if (!on) {
            // ending the split needs the service too: it goes off a moment later
            full(ctx)
            ui.postDelayed({ if (!on(ctx)) try { SplitService.inst?.disableSelf() } catch (e: Exception) { Errors.add(ctx, "half: " + e.message) } }, 1500)
            return
        }
        Prefs.get(ctx).edit().putInt("halfFails", 0).apply()
        prepare(ctx)
        if (state(ctx) == "access") {
            Hub.toast("במסך שנפתח: בחר ברשימה את Orbit Drive והפעל אותו")
            ui.postDelayed({ if (Hub.mainVisible) approve(ctx) }, 2200)
        }
    }

    /** The button on the screen: divided with the navigation app, or Orbit on the whole screen. The page asks for the split itself. */
    fun choose(ctx: Context, split: Boolean) {
        lost.clear()
        if (split) Prefs.get(ctx).edit().putInt("halfFails", 0).apply() else full(ctx)
    }

    private fun full(ctx: Context) {
        val a = ctx.applicationContext
        if (entering) cancel() else if (up()) out { front(a) }
    }

    fun approve(ctx: Context): Boolean = Launcher.settings(ctx, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

    // ---------- dividing the screen ----------

    /** Both halves are on the screen. */
    fun up(): Boolean = HalfActivity.inst?.let { it.started && it.isInMultiWindowMode } == true

    fun enter() {
        val a = Hub.activity?.get()?.applicationContext ?: return
        if (entering || up() || !Hub.mainOn || Phone.reversing() || state(a) != "ready" || !Rules.mayReturn(lost, SystemClock.elapsedRealtime())) return
        token++
        entering = true
        steps.setLength(0)
        note("אנדרואיד ${Build.VERSION.SDK_INT}")
        when {
            direct() -> beside(a)
            maybeSplit -> again(a)
            else -> split(a, true)
        }
    }

    /** Android 12L and up: Orbit's half opens first and puts the navigation app beside itself. */
    private fun beside(a: Context) {
        if (!openHalf(a)) return
        until(3000, { HalfActivity.inst?.started == true }) {
            step(500) {
                val h = HalfActivity.inst
                val i = nav(a)
                if (h == null || i == null) { failed(a, "אין מסך"); return@step }
                if (!run(a) { h.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)) }) return@step
                until(4500, { up() }) { ok -> if (ok) done(a) else if (SplitService.inst != null) split(a, false) else failed(a, "לא חולק") }
            }
        }
    }

    /** The split may still be standing behind the home screen: then Orbit's half only has to come back to it. */
    private fun again(a: Context) {
        note("חזרה")
        if (!openHalf(a)) return
        until(2000, { up() }) { ok -> if (ok) done(a) else split(a, true) }
    }

    /** Up to Android 12: the navigation app comes to the front, the system divides the screen, and Orbit's half opens in the free side. */
    private fun split(a: Context, retry: Boolean) {
        val i = nav(a) ?: return failed(a, "אין אפליקציית ניווט")
        val from = SystemClock.elapsedRealtime()
        if (!run(a) { a.startActivity(i) }) return
        until(4000, { SplitService.frontAt >= from && SplitService.front == NavWindow.pkg(a) }) { seen ->
            note(if (seen) "Waze מקדימה" else "Waze לא דיווח")
            step(600) {
                // just switched on, the service needs a moment
                until(3000, { SplitService.inst != null }) { there ->
                    if (!there) { failed(a, "השירות לא פועל"); return@until }
                    val ok = SplitService.toggle()
                    note(if (ok) "חלוקה נשלחה" else "חלוקה נדחתה")
                    step(1100) {
                        if (openHalf(a)) until(4500, { up() }) { both ->
                            // an old split nobody knew about was ended by asking: once more from the start
                            if (both) done(a) else if (ok && retry) split(a, false) else failed(a, "לא חולק")
                        }
                    }
                }
            }
        }
    }

    private fun nav(a: Context): Intent? {
        val p = NavWindow.pkg(a) ?: return null
        Takeover.userOpened(p)
        return a.packageManager.getLaunchIntentForPackage(p)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun openHalf(a: Context) = run(a) { a.startActivity(Intent(a, HalfActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    private fun run(a: Context, f: () -> Unit): Boolean = try { f(); true } catch (e: Exception) { Errors.add(a, "half: " + e.message); failed(a, "שגיאה"); false }

    private fun step(ms: Long, f: () -> Unit) {
        val t = token
        ui.postDelayed({ if (t == token) { if (Phone.reversing()) stop() else f() } }, ms)
    }

    /** Looks again and again until it is so, or the time is over. */
    private fun until(ms: Long, test: () -> Boolean, then: (Boolean) -> Unit) {
        val t = token
        val end = SystemClock.elapsedRealtime() + ms
        ui.post(object : Runnable {
            override fun run() {
                if (t != token) return
                if (Phone.reversing()) { stop(); return }
                val ok = test()
                if (ok || SystemClock.elapsedRealtime() >= end) then(ok) else ui.postDelayed(this, 150)
            }
        })
    }

    private fun note(s: String) { if (steps.isNotEmpty()) steps.append(" · "); steps.append(s) }
    private fun save(a: Context) = Prefs.get(a).edit().putString("halfLog", "${android.text.format.DateFormat.format("HH:mm dd/MM", System.currentTimeMillis())} · $steps").apply()

    /** Gives up quietly: the reversing camera, or the user opened something. */
    private fun stop() { token++; entering = false; maybeSplit = true }

    private fun done(a: Context) {
        token++
        entering = false
        maybeSplit = true
        since = SystemClock.elapsedRealtime()
        note("עובד")
        save(a)
        Prefs.get(a).edit().putBoolean("halfWorked", true).putInt("halfFails", 0).apply()
        OverlayService.hide()
    }

    private fun failed(a: Context, why: String) {
        stop()
        note(why)
        save(a)
        val p = Prefs.get(a)
        p.edit().putInt("halfFails", p.getInt("halfFails", 0) + 1).apply()
        front(a)
        if (state(a) == "failed") Hub.jsHome("window.navWinFailed&&navWinFailed('failed')")
    }

    private fun front(a: Context) = try { a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Errors.add(a, "half: " + e.message) }

    /** The page no longer wants it (one of Orbit's screens was opened at that very moment). */
    fun cancel() {
        if (!entering) return
        stop()
        Hub.activity?.get()?.let { front(it.applicationContext) }
    }

    /** The user opens another app while the screen is being divided. */
    fun drop() { if (entering) stop() }

    // ---------- while it is there ----------

    /** A drive to a place goes straight to the navigation app in its half. */
    fun send(i: Intent): Boolean {
        val h = HalfActivity.inst
        if (h == null || !up()) return false
        return try { h.applicationContext.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (e: Exception) { false }
    }

    /** Something is opened on the whole screen: the split ends first. */
    fun out(then: () -> Unit) {
        token++
        leaving = true
        if (!direct() && SplitService.toggle()) maybeSplit = false
        else HalfActivity.inst?.finishAndRemoveTask()
        ui.postDelayed({ then() }, 450)
        ui.postDelayed({ leaving = false }, 2500)
    }

    /**
     * Orbit's half fills the screen without the button being pressed: the divider was pulled away, or the navigation app closed. The home screen
     * comes and divides the screen again; three times within a minute, and it rests (Rules.mayReturn) until the button is pressed.
     */
    fun alone(ctx: Context) {
        if (entering || leaving) return
        maybeSplit = false
        lose()
        front(ctx.applicationContext)
    }

    private fun lose() {
        lost.addLast(SystemClock.elapsedRealtime())
        while (lost.size > 3) lost.removeFirst()
    }

    /** Orbit's half went away. Three times right after it came: the unit does not want it, so there is a pause. */
    fun gone() {
        val now = SystemClock.elapsedRealtime()
        if (entering || leaving || now - since > 10_000L) return
        lose()
    }

    fun report(ctx: Context): String {
        val log = Prefs.get(ctx).getString("halfLog", "") ?: ""
        return when (state(ctx)) {
            "access" -> "חסר אישור נגישות ל-Orbit Drive (רק כדי לחלק את המסך)"
            "none" -> "אפליקציית הניווט לא מותקנת"
            "failed" -> "המכשיר לא חילק את המסך. $log"
            else -> log.ifEmpty { "עוד לא נוסה" }
        }
    }
}
