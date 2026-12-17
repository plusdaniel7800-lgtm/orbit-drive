package com.orbit.drive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.widget.Toast
import androidx.core.content.ContextCompat

/**
 * The unit's CarPlay app (ZLINK / TLINK). It makes the connection by itself; Orbit only listens to what it says about it,
 * and never sends it anything.
 */
object Zlink {
    private const val STATUS = "com.zjinnova.zlink"

    private lateinit var app: Context
    private var started = false
    private var at = 0L

    /** "" (never said), CONNECTING, CONNECTED or OFF. */
    @Volatile var state = ""
        private set

    fun start(ctx: Context) {
        if (started) return
        started = true
        app = ctx.applicationContext
        try {
            ContextCompat.registerReceiver(app, receiver, IntentFilter(STATUS), ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) { Errors.add(app, "carplay watch: " + e.message) }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try {
                val status = i.getStringExtra("status") ?: return
                val mode = i.getStringExtra("phoneMode")
                Errors.seen(app, "zlinkSeen", status + (if (mode != null) "/$mode" else ""))
                state = Rules.linkState(state, status, mode)
                at = System.currentTimeMillis()
            } catch (e: Exception) { Errors.add(app, "carplay status: " + e.message) }
        }
    }

    /** CarPlay has the phone, or has been trying to for less than a minute. */
    fun busy(): Boolean = state == "CONNECTED" || (state == "CONNECTING" && System.currentTimeMillis() - at < 60_000L)

    /** The unit gets its internet from an iPhone's Personal Hotspot right now. */
    @Suppress("DEPRECATION")
    fun onIphoneHotspot(ctx: Context): Boolean = try {
        val w = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        w.isWifiEnabled && Rules.isIphoneHotspot(w.dhcpInfo?.gateway ?: 0)
    } catch (e: Exception) { false }

    /** CarPlay was opened while the iPhone is busy sharing its internet: say so, since the connection then often hangs. */
    fun hint(ctx: Context) {
        if (state == "CONNECTED" || !onIphoneHotspot(ctx)) return
        Toast.makeText(ctx.applicationContext, "האייפון משתף אינטרנט למכשיר. אם CarPlay נתקע על ״מתחבר״, כבה באייפון את ״נקודה אישית״", Toast.LENGTH_LONG).show()
    }
}
