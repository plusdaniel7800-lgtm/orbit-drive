package com.orbit.drive

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Real weather for the home screen, from open-meteo (free, no key), at the last known position.
 * Fetched at most every 30 minutes; a result is shown for up to 3 hours. Without internet or a position
 * nothing is sent, and the page keeps the weather hidden (no made-up numbers).
 */
object Weather {
    @Volatile private var busy = false

    fun refresh(ctx: Context) {
        val p = Prefs.get(ctx)
        val now = System.currentTimeMillis()
        val cached = p.getString("wx", null)
        val at = p.getLong("wxAt", 0L)
        if (cached != null && now - at in 0 until 3 * 3600_000L) Hub.jsMain("window.setWeather&&setWeather($cached)")
        if (busy || now - at in 0 until 30 * 60_000L) return
        val loc = Hub.lastLoc ?: lastKnown(ctx) ?: return
        busy = true
        Thread {
            try {
                val url = String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f&current=temperature_2m,weather_code&daily=temperature_2m_max,weather_code&forecast_days=3&timezone=auto",
                    loc.latitude, loc.longitude)
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 10000
                val body = try { c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) } } finally { c.disconnect() }
                val w = Rules.weatherFor(body)
                if (w != null) {
                    p.edit().putString("wx", w).putLong("wxAt", System.currentTimeMillis()).apply()
                    Hub.jsMain("window.setWeather&&setWeather($w)")
                }
            } catch (e: Exception) {
                // no internet right now: try again next time
            } finally {
                busy = false
            }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(ctx: Context): Location? {
        if (!CarData.has(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) && !CarData.has(ctx, Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val m = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { try { m.getLastKnownLocation(it) } catch (e: Exception) { null } }
            .maxByOrNull { it.time }
    }
}
