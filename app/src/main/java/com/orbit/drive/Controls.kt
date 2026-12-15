package com.orbit.drive

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.net.Uri
import android.provider.Settings
import android.view.KeyEvent

/** Settings and media buttons from the interface. */
object Controls {
    fun set(ctx: Context, key: String, json: String) {
        val v = json.trim('"')
        when (key) {
            "brightness" -> v.toDoubleOrNull()?.let { brightness(ctx, it.toInt()) }
            "vol" -> v.toDoubleOrNull()?.let { volume(ctx, it.toInt()) }
            "volStep" -> v.toDoubleOrNull()?.let { VolumeWatcher.step(ctx, it.toInt()) }
            "wifi" -> Launcher.start(ctx, Intent(if (android.os.Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS))
            "bt" -> Launcher.start(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            "hot" -> Launcher.open(ctx, "hotspot")
            "data" -> Launcher.start(ctx, Intent(if (android.os.Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS))
            "dnd" -> dnd(ctx, v == "true")
        }
        Prefs.get(ctx).edit().putString("cfg_$key", v).apply()
        if (key == "navApp") Prefs.get(ctx).edit().putString("navApp", v).apply()
    }

    private fun brightness(ctx: Context, pct: Int) {
        val p = pct.coerceIn(5, 100)
        if (Settings.System.canWrite(ctx)) {
            val cr = ctx.contentResolver
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, p * 255 / 100)
        } else {
            Hub.activity?.get()?.let { a ->
                val lp = a.window.attributes
                lp.screenBrightness = p / 100f
                a.window.attributes = lp
            }
            val prefs = Prefs.get(ctx)
            if (!prefs.getBoolean("askedWrite", false)) {
                prefs.edit().putBoolean("askedWrite", true).apply()
                Hub.toast("כדי לשנות את הבהירות של כל המכשיר, אשר את Orbit Drive במסך שנפתח")
                Launcher.start(ctx, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + ctx.packageName)))
            }
        }
    }

    private fun volume(ctx: Context, pct: Int) {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * pct.coerceIn(0, 100) / 100.0).toInt(), 0)
    }

    private fun dnd(ctx: Context, on: Boolean) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.isNotificationPolicyAccessGranted) {
            nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        } else {
            Launcher.start(ctx, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
    }

    fun media(ctx: Context, cmd: String, arg: String) {
        val c = MediaListener.controller
        when (cmd) {
            "play", "pause", "next", "prev", "toggle" -> {
                if (c != null) {
                    val t = c.transportControls
                    when (cmd) {
                        "play" -> t.play()
                        "pause" -> t.pause()
                        "next" -> t.skipToNext()
                        "prev" -> t.skipToPrevious()
                        else -> if (c.playbackState?.state == android.media.session.PlaybackState.STATE_PLAYING) t.pause() else t.play()
                    }
                } else {
                    val code = when (cmd) {
                        "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                        "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                        "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                        "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                        else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                    }
                    val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                }
            }
            "seek" -> if (c != null) {
                val d = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                val f = arg.toDoubleOrNull() ?: 0.0
                if (d > 0) c.transportControls.seekTo((f * d).toLong())
            }
            "queue" -> arg.toLongOrNull()?.let { c?.transportControls?.skipToQueueItem(it) }
            "source" -> when (arg) {
                "spotify" -> Launcher.launch(ctx, "spotify")
                "apple" -> Launcher.launchPkg(ctx, "com.apple.android.music") || Launcher.launchPkg(ctx, Launcher.findPkg(ctx, listOf("carplay", "zlink", "carlink", "autokit")))
                "ytm" -> Launcher.launch(ctx, "ytm")
                "bt" -> Launcher.launch(ctx, "btmusic")
                "usb" -> Launcher.launch(ctx, "music")
            }
        }
    }
}
