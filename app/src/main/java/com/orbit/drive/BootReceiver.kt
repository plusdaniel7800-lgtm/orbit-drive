package com.orbit.drive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** The unit started, or Orbit was updated: bring up Orbit Drive (possible because it may draw over other apps). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val a = intent.action ?: return
        val updated = a == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!updated) Controls.startVolume(ctx)
        Startup.start(ctx)
        // keeps Orbit alive after this moment, so it can come back if the unit's own home screen appears later
        OverlayService.prepare(ctx)
        Startup.arrive(if (updated) "עדכון" else "הדלקת המכשיר")
    }
}