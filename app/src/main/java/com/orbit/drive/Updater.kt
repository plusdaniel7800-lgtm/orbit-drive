package com.orbit.drive

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.net.HttpURLConnection
import java.net.URL

/**
 * Keeps the design up to date from the internet: version.json + index.html at UPDATE_URL.
 * New designs apply on the next start (or right away from Settings > System > Check now).
 */
object Updater {
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)

    fun check(ctx: Context, force: Boolean) {
        val base = BuildConfig.UPDATE_URL.trimEnd('/')
        if (base.isEmpty()) {
            if (force) Hub.toast("כתובת העדכונים עוד לא הוגדרה")
            return
        }
        if (!running.compareAndSet(false, true)) return
        Prefs.get(ctx).edit().putLong("lastUpdateCheck", System.currentTimeMillis()).apply()
        Thread {
            try {
                val info = JSONObject(String(fetch("$base/version.json"), Charsets.UTF_8))
                val p = Prefs.get(ctx)
                val web = info.optInt("web", 0)
                val have = maxOf(p.getInt("webVersion", 0), Web.bundledVersion(ctx))
                var changed = false
                if (web > have && web != p.getInt("badWeb", -1)) {
                    val bytes = fetch("$base/index.html")
                    // only a complete, unchanged download is used: same size and fingerprint as announced
                    val size = info.optInt("size", 0)
                    val sha = info.optString("sha256", "")
                    val ok = bytes.size > 100000 && (size == 0 || bytes.size == size) && (sha.isEmpty() || sha256(bytes) == sha.lowercase())
                    if (!ok) Errors.add(ctx, "design $web download incomplete, ignored")
                    if (ok) {
                        val dir = Web.webDir(ctx)
                        val tmp = File(dir, "index.html.tmp")
                        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
                        if (tmp.renameTo(File(dir, "index.html"))) {
                            p.edit().putInt("webVersion", web).apply()
                            changed = true
                        }
                    }
                }
                val apk = info.optInt("apk", 0)
                val apkUrl = info.optString("apkUrl", "")
                if (apk > BuildConfig.VERSION_CODE && apkUrl.isNotEmpty()) {
                    if (force) Launcher.start(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(apkUrl)))
                    else Hub.toast("יש גרסה חדשה של האפליקציה: הגדרות ← מערכת ← בדוק עכשיו")
                }
                when {
                    changed && force -> { Hub.toast("העיצוב עודכן"); Hub.reload() }
                    changed -> Hub.toast("עיצוב חדש ירד ויופעל בהדלקה הבאה")
                    force && apk <= BuildConfig.VERSION_CODE -> Hub.toast("הגרסה עדכנית")
                }
            } catch (e: Exception) {
                if (force) Hub.toast("אין חיבור לאינטרנט, ננסה שוב אחר כך")
            } finally {
                running.set(false)
            }
        }.start()
    }

    private fun sha256(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private fun fetch(url: String): ByteArray {
        val c = URL("$url?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 30000
        c.useCaches = false
        return try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
    }
}
