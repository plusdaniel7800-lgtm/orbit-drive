package com.orbit.drive

import android.content.Context
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keeps the last problems (from the interface and from the app) so the unit check can show them. */
object Errors {
    @Synchronized fun add(ctx: Context, msg: String) {
        val p = Prefs.get(ctx)
        val arr = try { JSONArray(p.getString("errors", "[]")) } catch (e: Exception) { JSONArray() }
        val line = SimpleDateFormat("HH:mm", Locale.US).format(Date()) + " " + msg.take(240)
        val out = JSONArray()
        out.put(line)
        for (i in 0 until minOf(arr.length(), 11)) out.put(arr.optString(i))
        p.edit().putString("errors", out.toString()).apply()
    }

    fun list(ctx: Context): List<String> {
        val arr = try { JSONArray(Prefs.get(ctx).getString("errors", "[]")) } catch (e: Exception) { JSONArray() }
        return (0 until arr.length()).map { arr.optString(it) }
    }

    /** Media sources seen on this unit (sessions and notifications), for the unit check. */
    @Synchronized fun seen(ctx: Context, key: String, value: String) {
        val p = Prefs.get(ctx)
        val set = (p.getStringSet(key, emptySet()) ?: emptySet()).toMutableSet()
        if (set.add(value) && set.size < 30) p.edit().putStringSet(key, set).apply()
    }

    fun seenList(ctx: Context, key: String): Set<String> = Prefs.get(ctx).getStringSet(key, emptySet()) ?: emptySet()
}
