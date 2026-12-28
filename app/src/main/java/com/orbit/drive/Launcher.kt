package com.orbit.drive

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat

/** Opens apps, settings screens, calls and navigation. */
object Launcher {
    private val ALIASES = mapOf(
        "waze" to listOf("com.waze"),
        "gmaps" to listOf("com.google.android.apps.maps"),
        "moovit" to listOf("com.tranzmate"),
        "spotify" to listOf("com.spotify.music"),
        "ytm" to listOf("com.google.android.apps.youtube.music"),
        "chrome" to listOf("com.android.chrome"),
        "aa" to listOf("com.google.android.projection.gearhead"),
    )

    /** Words that find the unit's own apps; package names differ between firmwares. */
    val FIND = mapOf(
        "carplay" to Rules.CARPLAY,
        "cam" to listOf("avm", "reverse", "backcar", "camera"),
        "files" to listOf("filemanager", "explorer", "file"),
        "radio" to listOf("radio", "fm"),
        "btmusic" to listOf("btmusic", "bluetooth music", "a2dp", "com.tw.bt"),
        "btphone" to listOf("btphone", "bluetooth", "dialer", "phone", ".bt"),
        "music" to listOf("music"),
        "swc" to listOf("steer", "swc", "wheel", "carsetting", "canbus"),
        "weather" to listOf("weather"),
        "cal" to listOf("calendar"),
        "msg" to listOf("whatsapp", "messag", "mms"),
    )

    fun packagesOf(id: String): List<String> = ALIASES[id] ?: listOf(id)

    fun start(ctx: Context, intent: Intent, opts: android.os.Bundle? = null): Boolean {
        Startup.userLeft()
        NavWindow.left()
        Half.drop()
        // beside the navigation app: whatever is opened gets the whole screen, so the split ends first
        if (Half.up()) {
            if (intent.component == null && intent.resolveActivity(ctx.packageManager) == null) return false
            Half.out { go(ctx, intent, opts) }
            return true
        }
        return go(ctx, intent, opts)
    }

    private fun go(ctx: Context, intent: Intent, opts: android.os.Bundle?): Boolean = try {
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), opts)
        true
    } catch (e: Exception) {
        false
    }

    /** Opens a settings screen: the bar stays away from it. */
    fun settings(ctx: Context, intent: Intent): Boolean {
        Hub.ownSettingsOpen = true
        val ok = start(ctx, intent)
        if (!ok) Hub.ownSettingsOpen = false
        return ok
    }

    fun findPkg(ctx: Context, words: List<String>): String? {
        val pm = ctx.packageManager
        val acts = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        for (w in words) {
            val hit = acts.firstOrNull {
                val pkg = it.activityInfo.packageName
                pkg != ctx.packageName && (pkg.lowercase().contains(w) || it.loadLabel(pm).toString().lowercase().contains(w))
            }
            if (hit != null) return hit.activityInfo.packageName
        }
        return null
    }

    fun launchPkg(ctx: Context, pkg: String?, withBar: Boolean = true): Boolean {
        if (pkg == null || pkg == ctx.packageName) return false
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        Takeover.userOpened(pkg)
        val ok = start(ctx, i, NavWindow.fullScreen(ctx, pkg))
        if (ok && Rules.isCarplay(pkg)) Zlink.hint(ctx)
        if (ok) {
            Hub.ownSettingsOpen = !withBar
            if (withBar) OverlayService.show(ctx)
        }
        return ok
    }

    fun launch(ctx: Context, id: String) {
        val ok = when {
            id == "android-settings" -> settings(ctx, Intent(Settings.ACTION_SETTINGS))
            ALIASES.containsKey(id) -> ALIASES.getValue(id).any { launchPkg(ctx, it) }
            FIND.containsKey(id) -> launchPkg(ctx, findPkg(ctx, FIND.getValue(id)))
            else -> launchPkg(ctx, id)
        }
        if (!ok) Hub.toast("האפליקציה לא נמצאה במכשיר")
    }

    private val barTest = android.os.Handler(android.os.Looper.getMainLooper())

    fun open(ctx: Context, k: String) {
        when (k) {
            "nav" -> launch(ctx, Prefs.get(ctx).getString("navApp", "waze") ?: "waze")
            "drv" -> launch(ctx, "carplay")
            "bluetooth" -> settings(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            "wifi" -> settings(ctx, Intent(Settings.ACTION_WIFI_SETTINGS))
            "hotspot" -> if (!settings(ctx, Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")))
                settings(ctx, Intent(Settings.ACTION_WIRELESS_SETTINGS))
            "swc" -> if (!launchPkg(ctx, findPkg(ctx, FIND.getValue("swc")), false)) settings(ctx, Intent(Settings.ACTION_SETTINGS))
            "overlay" -> settings(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)))
            // the speech voices screen (to install Google's female English voices); the main settings when the unit hides it
            "tts" -> if (!settings(ctx, Intent("com.android.settings.TTS_SETTINGS"))) settings(ctx, Intent(Settings.ACTION_SETTINGS))
            "write-settings" -> settings(ctx, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + ctx.packageName)))
            "home-app" -> Startup.askHome(ctx)
            "split-access" -> Half.approve(ctx)
            "notif" -> settings(ctx, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            "test-bar" -> {
                if (!Settings.canDrawOverlays(ctx)) Hub.toast("צריך אישור להופיע מעל אפליקציות")
                OverlayService.show(ctx)
                barTest.removeCallbacksAndMessages(null)
                barTest.postDelayed({ if (Hub.mainVisible) OverlayService.hide() }, 8000)
            }
            "app-settings" -> settings(ctx, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))
            "btphone" -> if (!launchPkg(ctx, findPkg(ctx, FIND.getValue("btphone")))) Hub.toast("לא נמצאה אפליקציית הטלפון של המכשיר")
            else -> launch(ctx, k)
        }
    }

    fun call(ctx: Context, number: String) {
        // through the connected phone when the unit's Bluetooth takes the number; its own call screen comes up
        if (Phone.dial(number)) { Hub.toast("מחייג דרך הטלפון"); return }
        val uri = Uri.parse("tel:" + Uri.encode(number))
        val canCall = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        if (!(canCall && start(ctx, Intent(Intent.ACTION_CALL, uri)))) start(ctx, Intent(Intent.ACTION_DIAL, uri))
    }

    fun navTo(ctx: Context, lat: String, lon: String) {
        val waze = Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?ll=$lat,$lon&navigate=yes")).setPackage("com.waze")
        // the small window is on the home screen: the drive starts right there
        if (NavWindow.pkg(ctx) == "com.waze" && (NavWindow.openIn(waze) || Half.send(waze))) return
        val ok = start(ctx, waze, NavWindow.fullScreen(ctx, "com.waze")) || start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon")))
        if (ok) {
            Hub.ownSettingsOpen = false
            OverlayService.show(ctx)
        } else Hub.toast("לא נמצאה אפליקציית ניווט")
    }

    fun navFav(ctx: Context, which: String) {
        val fav = if (which == "work") "work" else "home"
        val waze = Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?favorite=$fav&navigate=yes")).setPackage("com.waze")
        if (NavWindow.pkg(ctx) == "com.waze" && (NavWindow.openIn(waze) || Half.send(waze))) return
        if (start(ctx, waze, NavWindow.fullScreen(ctx, "com.waze"))) {
            Hub.ownSettingsOpen = false
            OverlayService.show(ctx)
        } else Hub.toast("Waze לא נמצא במכשיר")
    }

    @Suppress("DEPRECATION")
    fun placeName(ctx: Context, lat: String, lon: String, key: String) {
        try {
            if (!android.location.Geocoder.isPresent()) return
            val a = android.location.Geocoder(ctx, java.util.Locale("he", "IL")).getFromLocation(lat.toDouble(), lon.toDouble(), 1)?.firstOrNull() ?: return
            val street = listOfNotNull(a.thoroughfare, a.subThoroughfare).joinToString(" ").ifEmpty { a.locality ?: return }
            Hub.jsMain("window.placeName&&placeName(${org.json.JSONObject.quote(key)},${org.json.JSONObject.quote(street)})")
        } catch (e: Exception) { /* no internet or no service: the card says it without a street */ }
    }

    /** Direct tuning depends on the unit's firmware; until the unit check finds a way in, open its own radio. */
    fun radio(ctx: Context, cmd: String, @Suppress("UNUSED_PARAMETER") arg: String) {
        if (cmd == "open") launch(ctx, "radio")
    }

    /** From the bar over other apps: back to Orbit, optionally straight into one of its screens. */
    fun home(ctx: Context, k: String) {
        if (k == "nav") {
            open(ctx, "nav"); return
        }
        OverlayService.hide()
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("go", k)
        start(ctx, i)
    }
}
