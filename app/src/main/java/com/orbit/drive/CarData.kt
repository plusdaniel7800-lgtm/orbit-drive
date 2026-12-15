package com.orbit.drive

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.text.format.DateUtils
import android.util.Base64
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Real data from the unit: speed, contacts, recent calls and installed apps. */
object CarData {
    private var lm: LocationManager? = null

    fun has(ctx: Context, perm: String) = ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED

    @Volatile var appsDirty = false
    @Volatile private var lastFix = 0L
    private val gpsWatch = android.os.Handler(Looper.getMainLooper())
    /** No GPS fix for 5 seconds (tunnel, garage): the speed goes to 0 instead of freezing on the last value. */
    private val staleCheck = object : Runnable {
        override fun run() {
            if (lastFix > 0 && System.currentTimeMillis() - lastFix > 5000 && Hub.lastSpeed != 0.0) {
                Hub.lastSpeed = 0.0
                Hub.js("window.setSpeed&&setSpeed(0)")
            }
            gpsWatch.postDelayed(this, 2000)
        }
    }

    private val listener = LocationListener { loc ->
        Hub.lastLoc = loc
        lastFix = System.currentTimeMillis()
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        Hub.lastSpeed = kmh
        Hub.js("window.setSpeed&&setSpeed(${String.format(Locale.US, "%.1f", kmh)})")
        Hub.js("window.setPos&&setPos(${loc.latitude},${loc.longitude})")
    }

    @SuppressLint("MissingPermission")
    fun startGps(ctx: Context) {
        if (lm != null || !has(ctx, Manifest.permission.ACCESS_FINE_LOCATION)) return
        val m = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener, Looper.getMainLooper())
            lm = m
            gpsWatch.postDelayed(staleCheck, 2000)
        } catch (e: Exception) {
            lm = null
        }
    }

    fun gpsOn(ctx: Context): Boolean {
        val m = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return try { m.isProviderEnabled(LocationManager.GPS_PROVIDER) } catch (e: Exception) { false }
    }

    fun contacts(ctx: Context): String {
        val arr = JSONArray()
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return arr.toString()
        val seen = HashSet<String>()
        try {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.STARRED
                ),
                null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val num = c.getString(1) ?: continue
                    if (!seen.add(name + "|" + num.filter { it.isDigit() })) continue
                    arr.put(JSONObject().put("name", name).put("number", num).put("fav", c.getInt(2) == 1))
                }
            }
        } catch (e: Exception) {
        }
        if (arr.length() == 0) makerContacts(ctx)?.let { return it.toString() }
        return arr.toString()
    }

    /** Content providers of the unit's own apps that look like a Bluetooth phone book. */
    fun makerProviders(ctx: Context): List<String> {
        val maker = makerPackages(ctx).toSet()
        return try {
            ctx.packageManager.queryContentProviders(null as String?, 0, 0)
                .filter { it.packageName in maker || !it.packageName.startsWith("com.android") && !it.packageName.startsWith("com.google") }
                .flatMap { (it.authority ?: "").split(";") }
                .filter { a -> listOf("bt", "phone", "contact", "call", "book", "pb").any { a.lowercase().contains(it) } }
                .distinct()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Tries those providers: the first one with a name column and a number column wins. */
    fun makerContacts(ctx: Context): JSONArray? {
        for (auth in makerProviders(ctx)) {
            for (path in listOf("", "contacts", "contact", "phonebook", "pb", "book", "people")) {
                try {
                    val uri = android.net.Uri.parse("content://$auth" + if (path.isEmpty()) "" else "/$path")
                    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val cols = c.columnNames.map { it.lowercase() }
                        val ni = cols.indexOfFirst { it.contains("name") }
                        val pi = cols.indexOfFirst { it.contains("num") || it.contains("phone") || it.contains("tel") }
                        if (ni < 0 || pi < 0 || ni == pi) return@use
                        val arr = JSONArray()
                        val seen = HashSet<String>()
                        while (c.moveToNext() && arr.length() < 3000) {
                            val name = c.getString(ni) ?: continue
                            val num = c.getString(pi) ?: continue
                            if (!seen.add(name + "|" + num.filter { it.isDigit() })) continue
                            arr.put(JSONObject().put("name", name).put("number", num).put("fav", false))
                        }
                        if (arr.length() > 0) {
                            Prefs.get(ctx).edit().putString("pbSource", uri.toString()).apply()
                            return arr
                        }
                    }
                } catch (e: Exception) {
                }
            }
        }
        return null
    }

    fun recents(ctx: Context): String {
        val arr = JSONArray()
        if (!has(ctx, Manifest.permission.READ_CALL_LOG)) return arr.toString()
        val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault())
        val day = SimpleDateFormat("EEEE", Locale("he"))
        try {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.CACHED_NAME),
                null, null, CallLog.Calls.DATE + " DESC"
            )?.use { c ->
                var n = 0
                while (c.moveToNext() && n < 40) {
                    val num = c.getString(0) ?: continue
                    val type = when (c.getInt(1)) {
                        CallLog.Calls.INCOMING_TYPE -> "in"
                        CallLog.Calls.OUTGOING_TYPE -> "out"
                        else -> "miss"
                    }
                    val d = c.getLong(2)
                    val time = if (DateUtils.isToday(d)) hhmm.format(Date(d)) else day.format(Date(d))
                    arr.put(JSONObject().put("number", num).put("name", c.getString(3) ?: "").put("type", type).put("time", time))
                    n++
                }
            }
        } catch (e: Exception) {
        }
        return arr.toString()
    }

    fun apps(ctx: Context): String {
        val pm = ctx.packageManager
        val acts = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val arr = JSONArray()
        val seen = HashSet<String>()
        for (ri in acts.sortedBy { it.loadLabel(pm).toString().lowercase() }) {
            val pkg = ri.activityInfo.packageName
            if (pkg == ctx.packageName || !seen.add(pkg)) continue
            val system = (ri.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            arr.put(
                JSONObject()
                    .put("id", pkg)
                    .put("name", ri.loadLabel(pm).toString())
                    .put("system", system)
                    .put("icon", iconData(ri.loadIcon(pm)))
            )
        }
        return arr.toString()
    }

    private fun iconData(d: Drawable): String {
        return try {
            val size = 96
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            d.setBounds(0, 0, size, size)
            d.draw(cv)
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            ""
        }
    }

    /** Pre-installed packages that are not stock Android/Google: tells us how this firmware names its own apps. */
    fun makerPackages(ctx: Context): List<String> {
        val pm = ctx.packageManager
        return pm.getInstalledApplications(0)
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0 }
            .map { it.packageName }
            .filter { !it.startsWith("com.android") && !it.startsWith("com.google") && !it.startsWith("android") && it != "com.qualcomm" }
            .sorted()
    }
}
