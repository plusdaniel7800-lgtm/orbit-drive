package com.orbit.drive

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager

/**
 * The navigation app in a small window on the home screen. Two ways, tried in this order (Rules.navWay):
 * "tw", Topway's own navigation window: the app is opened with NAVI=OPEN and the unit puts it where its own settings say;
 * "own", Android's free-form windows: Orbit asks for a window exactly on the frame that the page draws.
 * Whether the unit really does it shows only when tried: if the app covers the whole screen instead, Orbit comes back and goes on
 * to the next way, until the user switches it on again. Main thread only.
 */
object NavWindow {
    /** Android's names for "a free window" and "the whole screen" (WindowConfiguration), handed over in the launch options. */
    private const val MODE = "android.activity.windowingMode"
    private const val FULL = 1
    private const val FREE = 5
    /** Topway's firmware opens the navigation app in its own window when it is started with this. */
    private const val TW_KEY = "NAVI"
    private const val TW_OPEN = "OPEN"

    var up = false
        private set
    /** The window went away for something else; when Orbit is back in front, the page puts it up again. */
    var gone = false
    private var rect: Rect? = null
    /** The way the window that is up now was opened. */
    private var way = ""
    private var openedAt = 0L
    private val lost = ArrayDeque<Long>()
    private val ui = Handler(Looper.getMainLooper())

    private fun on(ctx: Context) = Prefs.get(ctx).getString("cfg_navWin", "true") == "true"

    fun pkg(ctx: Context): String? = Launcher.packagesOf(Prefs.get(ctx).getString("navApp", "waze") ?: "waze")
        .firstOrNull { ctx.packageManager.getLaunchIntentForPackage(it) != null }

    private fun boot(ctx: Context) = try { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, 0) } catch (e: Exception) { 0 }

    /** What the page is told (navWin): ready, perm, restart, failed, none or off; for half a screen see Half.state. */
    fun state(ctx: Context): String = if (Half.on(ctx)) Half.state(ctx) else own(ctx).let { if (wayNow(ctx, it) != "") "ready" else it }

    private fun wayNow(ctx: Context, ownState: String = own(ctx)) = Prefs.get(ctx).let { Rules.navWay(ownState, it.getInt("navTwFails", 0), it.getBoolean("navTwWorked", false)) }

    /** For the unit check: which way is used, and whether it was seen working. */
    fun report(ctx: Context): String {
        val p = Prefs.get(ctx)
        val tw = if (p.getBoolean("navTwWorked", false)) "עבד" else if (p.getInt("navTwFails", 0) > 0) "נפתח על כל המסך" else "עוד לא נוסה"
        val own = if (p.getBoolean("navWinWorked", false)) "עבד" else if (p.getInt("navWinFails", 0) > 0) "נפתח על כל המסך" else "עוד לא נוסה"
        return "החלון של Topway: $tw · החלון של אנדרואיד: $own"
    }

    private fun own(ctx: Context): String {
        val p = Prefs.get(ctx)
        return Rules.navWindow(
            on(ctx), pkg(ctx) != null,
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT),
            Takeover.secure(ctx), allowed(ctx), p.getInt("navWinBoot", -1), boot(ctx),
            p.getInt("navWinFails", 0), p.getBoolean("navWinWorked", false), p.getInt("navWinFailBoot", -1)
        )
    }

    private fun allowed(ctx: Context) = try { Settings.Global.getInt(ctx.contentResolver, "enable_freeform_support", 0) == 1 } catch (e: Exception) { false }

    /** Android's own switch for free windows (the one in the developer options). It counts from the next start of the unit. */
    fun prepare(ctx: Context) {
        if (!on(ctx) || !Takeover.secure(ctx) || allowed(ctx) || ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)) return
        try {
            val cr = ctx.contentResolver
            Settings.Global.putInt(cr, "enable_freeform_support", 1)
            Settings.Global.putInt(cr, "force_resizable_activities", 1)
            Prefs.get(ctx).edit().putInt("navWinBoot", boot(ctx)).apply()
        } catch (e: Exception) { Errors.add(ctx, "nav window: " + e.message) }
    }

    /** The user switched it on or off in the settings. */
    fun switched(ctx: Context, on: Boolean) {
        lost.clear()
        if (on) { Prefs.get(ctx).edit().putInt("navWinFails", 0).putInt("navTwFails", 0).apply(); prepare(ctx) } else close()
        (Hub.activity?.get() as? MainActivity)?.refreshState()
    }

    private fun options(mode: Int, r: Rect?): Bundle =
        ((if (r != null) ActivityOptions.makeBasic().setLaunchBounds(r) else ActivityOptions.makeBasic()).toBundle() ?: Bundle()).apply { putInt(MODE, mode) }

    /** The page's frame, as parts of the screen; all zero: take the window away. */
    fun show(x: Double, y: Double, w: Double, h: Double) {
        val a = Hub.activity?.get() ?: return
        if (Half.on(a)) { if (w <= 0 || h <= 0) Half.cancel() else Half.enter(); return }
        if (w <= 0 || h <= 0) { close(); return }
        if (!Hub.mainOn || Phone.reversing()) return
        way = wayNow(a)
        if (way == "") return
        val v = a.window.decorView
        val at = IntArray(2)
        v.getLocationOnScreen(at)
        rect = Rect(at[0] + (x * v.width).toInt(), at[1] + (y * v.height).toInt(), at[0] + ((x + w) * v.width).toInt(), at[1] + ((y + h) * v.height).toInt())
        open(a.packageManager.getLaunchIntentForPackage(pkg(a) ?: return) ?: return)
    }

    /** Opens it inside the frame: the app itself, or a drive to a place. False when there is no window now. */
    fun openIn(i: Intent): Boolean = up && open(i)

    private fun open(i: Intent): Boolean {
        val a = Hub.activity?.get() ?: return false
        val r = rect ?: return false
        return try {
            // a touch on Orbit must not take the focus: Android would bring Orbit forward and hide the window behind it
            a.window.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            up = true
            openedAt = SystemClock.elapsedRealtime()
            i.`package`?.let { Takeover.userOpened(it) }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (way == "tw") {
                a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED).putExtra(TW_KEY, TW_OPEN))
                ui.removeCallbacks(where)
                ui.postDelayed(where, 1500)
            } else a.startActivity(i, options(FREE, r))
            ui.removeCallbacks(settled)
            ui.postDelayed(settled, 8000)
            true
        } catch (e: Exception) {
            Errors.add(a, "nav window: " + e.message)
            fail(a)
            false
        }
    }

    /** Eight seconds later Orbit is still on the screen: the unit really put it in a window. */
    private val settled = Runnable {
        val a = Hub.activity?.get()
        if (up && a != null && Hub.mainOn) Prefs.get(a).edit().putBoolean(if (way == "tw") "navTwWorked" else "navWinWorked", true).putInt(if (way == "tw") "navTwFails" else "navWinFails", 0).apply()
    }

    /** Topway's window has a place of its own: the page moves its frame there, and the car and the clock beside it. */
    private val where = Runnable {
        val v = Hub.activity?.get()?.window?.decorView
        if (up && way == "tw" && v != null) {
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") Hub.activity?.get()?.windowManager?.defaultDisplay?.getRealMetrics(m)
            Thread {
                Rules.navRect(listOf("x", "y", "w", "h").map { prop("sys.tw.forcepip.$it") }, m.widthPixels, m.heightPixels)
                    ?.let { Hub.jsMain("window.navWinAt&&navWinAt(${it.joinToString(",")})") }
            }.start()
        }
    }

    /** What decides whether a window is possible here: the unit's own settings for it, and what the navigation app allows. */
    fun details(ctx: Context): String {
        val p = listOf("persist.tw.forcepip", "sys.tw.forcepip", "sys.tw.forcepip.x", "sys.tw.forcepip.y", "sys.tw.forcepip.w", "sys.tw.forcepip.h", "sys.tw.navi", "persist.tw.pip.corner")
            .map { it to prop(it) }.filter { it.second.isNotEmpty() }.joinToString(", ") { it.first.removePrefix("persist.").removePrefix("sys.") + "=" + it.second }
        val app = try {
            val i = ctx.packageManager.getLaunchIntentForPackage(pkg(ctx) ?: "")!!
            val a = ctx.packageManager.getActivityInfo(i.component!!, 0)
            "${a.name.substringAfterLast('.')} mode ${a.launchMode} orient ${a.screenOrientation}" + (a.windowLayout?.let { " min ${it.minWidth}x${it.minHeight}" } ?: "")
        } catch (e: Exception) { "לא מותקנת" }
        return "Topway: ${p.ifEmpty { "אין" }} · האפליקציה: $app · גרסת המערכת: ${prop("ro.build.version.sdk")}, ליבה ${System.getProperty("os.version")}"
    }

    /** One of the unit's own settings, only read; empty when it is not there. */
    fun prop(name: String): String = try {
        val p = ProcessBuilder("getprop", name).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { it.readText() }.trim()
    } catch (e: Exception) { "" }

    /** Something else is opened: the window is not ours to keep. */
    fun left() {
        if (!up) return
        up = false
        gone = true
        ui.removeCallbacks(settled)
        Hub.activity?.get()?.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    }

    /** An Orbit screen needs the whole display: Orbit to the front, the navigation goes on behind it. */
    private fun close() {
        if (!up) return
        left()
        val a = Hub.activity?.get() ?: return
        if (Hub.mainOn) front(a)
    }

    private fun front(a: Activity) = try { a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Errors.add(a, "nav window: " + e.message) }

    /** Orbit is no longer on the screen. True: it was the navigation app that covered everything, and Orbit is on its way back. */
    fun stopped(a: Activity, awake: Boolean): Boolean {
        val mine = up && awake && !Phone.reversing() && SystemClock.elapsedRealtime() - openedAt < 8000
        left()
        if (mine) { fail(a); front(a) }
        return mine
    }

    private fun fail(ctx: Context) {
        left()
        val p = Prefs.get(ctx)
        val key = if (way == "tw") "navTwFails" else "navWinFails"
        p.edit().putInt(key, p.getInt(key, 0) + 1).apply()
        if (way != "tw") p.edit().putInt("navWinFailBoot", boot(ctx)).apply()
        Hub.jsMain(if (wayNow(ctx) != "") "window.navWinAt&&navWinAt();window.navWinLost&&navWinLost()" else "window.navWinFailed&&navWinFailed('${own(ctx)}')")
    }

    /** Orbit was brought in front of the window (the Home button, or the window's own ✕): the page puts it back, but not in an endless fight. */
    fun cameFront(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        if (!up || now - openedAt < 1500) return
        left()
        gone = false
        if (!Rules.mayReturn(lost, now)) return
        lost.addLast(now)
        while (lost.size > 3) lost.removeFirst()
        Hub.jsMain("window.navWinLost&&navWinLost()")
    }

    /** Full screen, for the same app when it is opened from the row: without this Android would bring it back in the small window. */
    fun fullScreen(ctx: Context, pkg: String): Bundle? =
        if (pkg == pkg(ctx) && Prefs.get(ctx).getBoolean("navWinWorked", false)) options(FULL, null) else null

    /** While a free window is up Android shows its own bars again: the page makes room for them. */
    fun bars(v: View, top: Int, bottom: Int) {
        val h = v.height
        if (h <= 0) return
        val on = up && top + bottom > 0
        Hub.jsMain("window.setBars&&setBars(${if (on) top.toDouble() / h else 0.0},${if (on) bottom.toDouble() / h else 0.0})")
    }
}
