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
            "wifi" -> Launcher.settings(ctx, Intent(if (android.os.Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS))
            "bt" -> Launcher.settings(ctx, Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            "hot" -> Launcher.open(ctx, "hotspot")
            "data" -> Launcher.settings(ctx, Intent(if (android.os.Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS))
            "dnd" -> dnd(ctx, v == "true")
            "beep" -> touchSounds(ctx, v == "true")
            "oneLook" -> Takeover.oneLook(ctx, v == "true")
            "hideBars" -> Takeover.hideBars(ctx, v == "true")
        }
        Prefs.get(ctx).edit().putString("cfg_$key", v).apply()
        if (key == "dockPct" || key == "dockLift") OverlayService.refit()
        if (key == "navApp") Prefs.get(ctx).edit().putString("navApp", v).apply()
        if (key == "navWin") { Half.switched(ctx, v == "half"); NavWindow.switched(ctx, v == "true") }
        if (key == "split") Half.choose(ctx, v == "true")
        if (key == "eq" || key == "bass" || key == "treble") applySound(ctx)
    }

    // ---------- sound: the unit's global equaliser and bass (audio session 0) ----------

    private var eq: android.media.audiofx.Equalizer? = null
    private var bb: android.media.audiofx.BassBoost? = null
    private var eqTried = false

    /** Many head units let any app set the global equaliser; some refuse. The page shows the EQ rows only when this is true. */
    @Synchronized fun eqSupported(ctx: Context): Boolean {
        openEq(ctx)
        return eq != null
    }

    @Synchronized private fun openEq(ctx: Context) {
        if (eqTried) return
        eqTried = true
        eq = try { android.media.audiofx.Equalizer(0, 0).apply { enabled = true } } catch (e: Throwable) { Errors.add(ctx, "equaliser: " + e.message); null }
        bb = try { android.media.audiofx.BassBoost(0, 0).takeIf { it.strengthSupported }?.apply { enabled = true } } catch (e: Throwable) { null }
    }

    /** Puts the saved equaliser, treble and bass on the unit (at start, on wake, and when a setting changes). */
    @Synchronized fun applySound(ctx: Context) {
        openEq(ctx)
        val p = Prefs.get(ctx)
        eq?.let { e ->
            try {
                val page = (p.getString("cfg_eq", "") ?: "").trim('[', ']').split(',').mapNotNull { it.trim().toDoubleOrNull() }.ifEmpty { List(10) { 0.0 } }
                val treble = p.getString("cfg_treble", "0")?.toDoubleOrNull() ?: 0.0
                val range = e.bandLevelRange
                for (b in 0 until e.numberOfBands) {
                    val fc = e.getCenterFreq(b.toShort()) / 1000.0
                    val mb = (Rules.eqLevel(page, fc, treble) * 100).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                    e.setBandLevel(b.toShort(), mb.toShort())
                }
            } catch (ex: Throwable) { Errors.add(ctx, "equaliser: " + ex.message) }
        }
        val bass = p.getString("cfg_bass", "0")?.toDoubleOrNull() ?: 0.0
        try { bb?.setStrength((bass.coerceIn(0.0, 10.0) * 100).toInt().toShort()) } catch (ex: Throwable) {}
    }

    /** The car started or woke up: the volume the user chose for the start, if they chose one. */
    fun startVolume(ctx: Context) {
        val v = Prefs.get(ctx).getString("cfg_startVol", null)?.toDoubleOrNull() ?: return
        volume(ctx, v.toInt())
    }

    private fun touchSounds(ctx: Context, on: Boolean) {
        if (!Settings.System.canWrite(ctx)) { askWrite(ctx); return }
        try {
            Settings.System.putInt(ctx.contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, if (on) 1 else 0)
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (on) am.loadSoundEffects() else am.unloadSoundEffects()
        } catch (e: Exception) { Errors.add(ctx, "touch sounds: " + e.message) }
    }

    private fun askWrite(ctx: Context) {
        val prefs = Prefs.get(ctx)
        if (!Rules.mayAskAgain(System.currentTimeMillis(), prefs.getLong("askWriteAt", 0L))) return
        prefs.edit().putLong("askWriteAt", System.currentTimeMillis()).apply()
        Hub.toast("כדי לשנות הגדרות של כל המכשיר (בהירות, צלילי מגע), אשר את Orbit Drive במסך שנפתח")
        Launcher.settings(ctx, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + ctx.packageName)))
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
            askWrite(ctx)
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
            Launcher.settings(ctx, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
    }

    fun media(ctx: Context, cmd: String, arg: String) {
        val c = MusicSources.direct()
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
                } else if ((MusicSources.fromPhone() || (MusicSources.namelessFromPhone())) && Phone.music(cmd, MusicSources.plainIsPlaying())) {
                    // Topway's own Bluetooth player takes no media keys: its command service does it
                    MusicSources.mark("topway")
                    if (cmd != "next" && cmd != "prev") MusicSources.assumePlaying(if (cmd == "toggle") !MusicSources.plainIsPlaying() else cmd == "play")
                } else if (MusicSources.hasTopwayBt() && (MusicSources.fromPhone() || MusicSources.namelessFromPhone())) {
                    // the command service is not there: the same order as the wheel buttons, which the unit hands to whatever plays
                    val on = MusicSources.plainIsPlaying()
                    if ((cmd == "play" && on) || (cmd == "pause" && !on)) return
                    MusicSources.mark("topway")
                    ctx.sendBroadcast(Intent("com.unisound.unicar.broadcast.action").putExtra("type", if (cmd == "next" || cmd == "prev") cmd else "pp"))
                    if (cmd != "next" && cmd != "prev") MusicSources.assumePlaying(!on)
                } else {
                    // nothing to control directly (Bluetooth or maker player): send the media keys, as the wheel buttons do
                    MusicSources.mark("keys")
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
                "apple" -> Launcher.launchPkg(ctx, "com.apple.android.music") || Launcher.launchPkg(ctx, Launcher.findPkg(ctx, Rules.CARPLAY))
                "ytm" -> Launcher.launch(ctx, "ytm")
                "bt" -> Launcher.launch(ctx, "btmusic")
                "usb" -> Launcher.launch(ctx, "music")
            }
        }
    }
}
