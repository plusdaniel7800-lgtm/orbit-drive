package com.orbit.drive

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface

/** What the interface can ask the car to do. In the page it is window.CarNative (wrapped as CarHost). */
class Bridge(ctx: Context) {
    private val app = ctx.applicationContext
    private val ui = Handler(Looper.getMainLooper())

    @JavascriptInterface fun speak(text: String, lang: String) { Speech.say(app, text) }
    @JavascriptInterface fun open(k: String) { ui.post { Launcher.open(app, k) } }
    @JavascriptInterface fun launch(id: String) { ui.post { Launcher.launch(app, id) } }
    @JavascriptInterface fun set(key: String, json: String) { ui.post { Controls.set(app, key, json) } }
    @JavascriptInterface fun call(number: String) { ui.post { Launcher.call(app, number) } }
    @JavascriptInterface fun radio(cmd: String, arg: String) { ui.post { Launcher.radio(app, cmd, arg) } }
    @JavascriptInterface fun media(cmd: String, arg: String) { ui.post { Controls.media(app, cmd, arg) } }
    @JavascriptInterface fun update() { Updater.check(app, true) }
    @JavascriptInterface fun navTo(lat: String, lon: String) { ui.post { Launcher.navTo(app, lat, lon) } }
    /** Waze's own saved "home" or "work". */
    @JavascriptInterface fun navFav(which: String) { ui.post { Launcher.navFav(app, which) } }
    /** The street of a place the car often goes to: window.placeName(key, name). Silent when the unit cannot tell. */
    @JavascriptInterface fun placeName(lat: String, lon: String, key: String) { Thread { Launcher.placeName(app, lat, lon, key) }.start() }
    /** Where the small navigation window belongs, as parts of the screen (0 to 1); all zero: none. */
    @JavascriptInterface fun navWindow(x: String, y: String, w: String, h: String) {
        val v = listOf(x, y, w, h).map { it.toDoubleOrNull() ?: 0.0 }
        ui.post { NavWindow.show(v[0], v[1], v[2], v[3]) }
    }
    /** The one-time step that gives Orbit its permissions. */
    @JavascriptInterface fun takeover() { Takeover.run(app) }
    @JavascriptInterface fun lang(l: String) { Prefs.get(app).edit().putString("lang", l).apply() }
    @JavascriptInterface fun home(k: String) { ui.post { Launcher.home(app, k) } }
    @JavascriptInterface fun dockSize(mini: Boolean) { ui.post { OverlayService.resize(mini) } }
    @JavascriptInterface fun diag(): String = Diag.run(app)
    /** Same check without freezing the screen: the answer comes back through window.onDiag. */
    @JavascriptInterface fun diagAsync() { Thread { val r = try { Diag.run(app) } catch (e: Exception) { "[]" }; Hub.jsMain("window.onDiag&&onDiag($r)") }.start() }
    @JavascriptInterface fun log(msg: String) { Errors.add(app, msg) }
    @JavascriptInterface fun bootOk() { Hub.booted = true }
    /** The page asks before it speaks the greeting: once per 5 minutes (Rules.shouldGreet). Saying yes counts as greeting now. */
    @JavascriptInterface fun greetOk(): Boolean {
        val p = Prefs.get(app)
        val now = System.currentTimeMillis()
        if (!Rules.shouldGreet(now, p.getLong("lastGreet", 0L))) return false
        p.edit().putLong("lastGreet", now).apply()
        return true
    }
    /** The page for handing contacts over from the phone by Wi-Fi: open ("on") or closed. */
    @JavascriptInterface fun shareContacts(on: Boolean) { Thread { if (on) ContactShare.start(app) else ContactShare.stop() }.start() }
    /** Opens the file picker for a contacts file (.vcf). */
    @JavascriptInterface fun pickContacts() { ui.post {
        val pick = { (Hub.activity?.get() as? MainActivity)?.pickContacts(); Unit }
        // the picker belongs to the full home screen: from the half, that one comes first
        if (Half.up()) { Launcher.home(app, "tel"); ui.postDelayed(pick, 1300) } else pick()
    } }
}
