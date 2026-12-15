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

    /** How many contacts each source gave last time, for the unit check (source name → count, or -1 when it failed). */
    val contactSources = LinkedHashMap<String, Int>()

    /**
     * Contacts from every place on the unit, merged: one entry per number (Rules.mergeContacts), first name wins.
     * Order: the phone's contacts synced over Bluetooth (PBAP) → the unit's own contacts → the maker's Bluetooth
     * phone book (Topway, GOC…) → .vcf files on the unit or a USB stick → a file the user imported.
     * A source that fails is written down and skipped; the others still count.
     */
    @Synchronized fun contacts(ctx: Context): String {
        val lists = ArrayList<List<Pair<String, String>>>()
        val fav = HashSet<String>()
        contactSources.clear()
        fun source(name: String, get: () -> List<Pair<String, String>>) {
            val l = try { get() } catch (e: Exception) { Errors.add(ctx, "contacts $name: " + e.message); contactSources[name] = -1; return }
            contactSources[name] = l.size
            lists += l
        }
        val (local, bt) = androidContacts(ctx, fav)
        contactSources["אנשי קשר של המכשיר"] = local.size
        contactSources["סנכרון מהטלפון (PBAP)"] = bt.size
        lists += bt
        lists += local
        source("ספר הטלפונים של היצרן") { makerContacts(ctx) }
        source("קבצי vcf במכשיר וב-USB") { vcfFiles(ctx).flatMap { Rules.parseVcf(it.readText()) } }
        source("קובץ שיובא") { imported(ctx) }
        val arr = JSONArray()
        for ((name, number) in Rules.mergeContacts(lists)) {
            arr.put(JSONObject().put("name", name).put("number", number).put("fav", Rules.numberKey(number) in fav))
            if (arr.length() >= 5000) break
        }
        return arr.toString()
    }

    /** Android's contacts, split into the phone's synced ones (Bluetooth / PBAP accounts) and the rest. */
    private fun androidContacts(ctx: Context, fav: HashSet<String>): Pair<List<Pair<String, String>>, List<Pair<String, String>>> {
        val local = ArrayList<Pair<String, String>>()
        val bt = ArrayList<Pair<String, String>>()
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return local to bt
        fun read(withAccount: Boolean) = ctx.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            if (withAccount) arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.STARRED, "account_type")
            else arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.STARRED),
            null, null, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
        )
        val cur = try { read(true) } catch (e: Exception) { try { read(false) } catch (e2: Exception) { Errors.add(ctx, "contacts: " + e2.message); null } }
        cur?.use { c ->
            val hasAcc = c.columnCount > 3
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val num = c.getString(1) ?: continue
                if (c.getInt(2) == 1) fav += Rules.numberKey(num)
                val acc = if (hasAcc) (c.getString(3) ?: "").lowercase() else ""
                if (acc.contains("bluetooth") || acc.contains("pbap")) bt += name to num else local += name to num
            }
        }
        return local to bt
    }

    /** Content providers of the unit's own apps that look like a Bluetooth phone book. */
    fun makerProviders(ctx: Context): List<String> {
        return try {
            ctx.packageManager.queryContentProviders(null as String?, 0, 0)
                .flatMap { p -> (p.authority ?: "").split(";").filter { Rules.isPhoneBook(p.packageName, it) } }
                .distinct()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Every maker provider and path that has a name column and a number column; all of them, not just the first. */
    fun makerContacts(ctx: Context): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        val used = ArrayList<String>()
        for (auth in makerProviders(ctx)) {
            for (path in listOf("", "contacts", "contact", "phonebook", "pb", "book", "people")) {
                try {
                    val uri = android.net.Uri.parse("content://$auth" + if (path.isEmpty()) "" else "/$path")
                    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val cols = c.columnNames.map { it.lowercase() }
                        val ni = cols.indexOfFirst { it.contains("name") }
                        val pi = cols.indexOfFirst { it.contains("num") || it.contains("phone") || it.contains("tel") }
                        if (ni < 0 || pi < 0 || ni == pi) return@use
                        var n = 0
                        while (c.moveToNext() && n < 5000) {
                            val name = c.getString(ni) ?: continue
                            val num = c.getString(pi) ?: continue
                            out += name to num
                            n++
                        }
                        if (n > 0) used += uri.toString()
                    }
                } catch (e: Exception) {
                }
            }
        }
        Prefs.get(ctx).edit().putString("pbSource", used.joinToString(", ")).apply()
        return out
    }

    /** .vcf files where phones and Bluetooth put them: Download, Bluetooth, Documents, and the top of a USB stick or SD card. */
    fun vcfFiles(ctx: Context): List<java.io.File> {
        if (android.os.Build.VERSION.SDK_INT < 33 && !has(ctx, Manifest.permission.READ_EXTERNAL_STORAGE)) return emptyList()
        val roots = LinkedHashSet<java.io.File>()
        @Suppress("DEPRECATION") roots += android.os.Environment.getExternalStorageDirectory()
        try { java.io.File("/storage").listFiles()?.filter { it.isDirectory && it.name != "self" && it.name != "emulated" }?.forEach { roots += it } } catch (e: Exception) {}
        try { java.io.File("/mnt/media_rw").listFiles()?.filter { it.isDirectory }?.forEach { roots += it } } catch (e: Exception) {}
        val dirs = roots.flatMap { r -> listOf(r, java.io.File(r, "Download"), java.io.File(r, "Bluetooth"), java.io.File(r, "bluetooth"), java.io.File(r, "Documents")) }
        return dirs.flatMap { d -> try { d.listFiles()?.toList() ?: emptyList() } catch (e: Exception) { emptyList() } }
            .filter { it.isFile && it.name.endsWith(".vcf", true) && it.length() in 1..5_000_000 }
            .distinctBy { it.absolutePath }
            .take(20)
    }

    private fun importedFile(ctx: Context) = java.io.File(ctx.filesDir, "contacts.json")

    private fun imported(ctx: Context): List<Pair<String, String>> {
        val f = importedFile(ctx)
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        return (0 until arr.length()).map { arr.getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } }
    }

    /** Saves the contacts from a .vcf file the user picked. Returns how many were read (0: nothing usable). */
    fun importVcf(ctx: Context, uri: android.net.Uri): Int {
        return importText(ctx, ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return 0)
    }

    /** Keeps the contacts of a .vcf text, replacing an earlier import. Returns how many numbers were read. */
    fun importText(ctx: Context, text: String): Int {
        val list = Rules.parseVcf(text)
        if (list.isEmpty()) return 0
        val arr = JSONArray()
        for ((n, p) in list) arr.put(JSONArray().put(n).put(p))
        importedFile(ctx).writeText(arr.toString())
        return list.size
    }
    fun recents(ctx: Context): String {
        val arr = JSONArray()
        val hhmm = SimpleDateFormat("HH:mm", Locale.getDefault())
        val day = SimpleDateFormat("EEEE", Locale("he"))
        if (has(ctx, Manifest.permission.READ_CALL_LOG)) try {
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
        // many units keep calls only inside their Bluetooth app: then the calls Orbit heard itself
        if (arr.length() == 0) {
            val own = Phone.log()
            for (k in 0 until own.length()) {
                val o = own.getJSONObject(k)
                val d = o.optLong("at")
                arr.put(JSONObject().put("number", o.optString("number")).put("name", o.optString("name")).put("type", o.optString("type")).put("time", if (DateUtils.isToday(d)) hhmm.format(Date(d)) else day.format(Date(d))))
            }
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
