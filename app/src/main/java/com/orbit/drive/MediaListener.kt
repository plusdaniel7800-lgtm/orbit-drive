package com.orbit.drive

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import android.os.SystemClock
import android.util.Base64
import java.io.ByteArrayOutputStream
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.app.Notification
import android.media.session.MediaSession
import android.media.browse.MediaBrowser
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

/** Knows which song is playing in any app (Spotify, YouTube Music, Bluetooth...) and controls it. */
class MediaListener : NotificationListenerService() {
    companion object {
        var controller: MediaController? = null
        fun enabled(ctx: Context) = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
    }

    private var msm: MediaSessionManager? = null
    private var artKey = ""
    private var artData = ""
    private var lastPlain: Array<Any>? = null

    private val cb = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { push() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { push() }
        // the player closed: look for another one, or clear the screen
        override fun onSessionDestroyed() {
            val cn = ComponentName(this@MediaListener, MediaListener::class.java)
            controller?.unregisterCallback(this)
            controller = null
            pick(try { msm?.getActiveSessions(cn) } catch (e: Exception) { null })
        }
    }

    /** Sends the song to both screens; the cover only when it changed (it is big). */
    private var artSent = ""
    private fun send(o: JSONObject) {
        Hub.lastNow = o.toString()
        val key = artKey
        val out = if (o.has("art") && key == artSent) JSONObject(o.toString()).apply { remove("art") } else o
        if (o.has("art")) artSent = key
        Hub.js("window.setNowPlaying&&setNowPlaying($out)")
    }

    private fun clearNow() {
        artSent = ""
        Hub.lastNow = null
        Hub.js("window.setNowPlaying&&setNowPlaying(null)")
    }

    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list) }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val m = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        msm = m
        val cn = ComponentName(this, MediaListener::class.java)
        try {
            m.addOnActiveSessionsChangedListener(sessions, cn)
            pick(m.getActiveSessions(cn))
        } catch (e: SecurityException) {
        }
    }

    /** Players that post a media notification: use its session; if it has none, read the title from the notification itself. */
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        val ex = n.extras ?: return
        val token: MediaSession.Token? = try {
            ex.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)
        } catch (e: Exception) { null }
        if (token != null) {
            Errors.seen(this, "mediaSeen", "session:" + sbn.packageName)
            val c = MediaController(this, token)
            if (controller == null || c.playbackState?.state == PlaybackState.STATE_PLAYING) pick(listOf(c))
            return
        }
        if (controller == null && (getSystemService(AUDIO_SERVICE) as AudioManager).isMusicActive)
            Errors.seen(this, "notifSeen", sbn.packageName + ": " + (ex.getCharSequence(Notification.EXTRA_TITLE) ?: ""))
        val pkg = sbn.packageName.lowercase()
        val musicish = listOf("music", "btmusic", "bluetooth", "a2dp", "zlink", "carplay", "audio", "media", "player", "dofun", ".bt", "com.tw.").any { pkg.contains(it) }
        if (!musicish || controller != null) return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        Errors.seen(this, "mediaSeen", "notification:" + sbn.packageName)
        pushPlain(title, text, sbn.packageName, true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val lp = lastPlain ?: return
        if (controller == null && lp[2] == sbn.packageName) {
            lastPlain = null
            clearNow()
        }
    }

    /** Song info from a plain source (notification or music broadcast). */
    private fun pushPlain(title: String, artist: String, app: String, playing: Boolean) {
        if (title.isBlank()) return
        lastPlain = arrayOf(title, artist, app, playing)
        val o = JSONObject().put("title", title).put("artist", artist).put("playing", playing).put("app", app)
        val key = "$app|$title|$artist"
        if (key != artKey) {
            artKey = key
            artData = ""
            lookupArt(key, title, artist)
        }
        if (artData.isNotEmpty()) o.put("art", artData)
        send(o)
    }

    private val metaReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (controller != null) return
            val ex = i.extras
            if (ex != null) Errors.seen(this@MediaListener, "mediaSeen", "broadcast:" + i.action + " [" + ex.keySet().joinToString(",") + "]")
            val title = pickExtra(i, listOf("track", "title", "songname", "song", "name", "music_name", "musicName", "id3_title", "TITLE")) ?: return
            val artist = pickExtra(i, listOf("artist", "singer", "artistname", "id3_artist", "ARTIST")) ?: ""
            val playing = if (i.hasExtra("playing")) i.getBooleanExtra("playing", true) else if (i.hasExtra("isPlaying")) i.getBooleanExtra("isPlaying", true) else true
            Errors.seen(this@MediaListener, "mediaSeen", "broadcast:" + (i.action ?: ""))
            pushPlain(title, artist, i.action ?: "", playing)
        }
    }

    private fun pickExtra(i: Intent, keys: List<String>): String? {
        val ex = i.extras ?: return null
        for (k in ex.keySet()) {
            if (keys.any { it.equals(k, true) }) {
                val v = ex.get(k)?.toString()?.trim()
                if (!v.isNullOrEmpty()) return v
            }
        }
        return null
    }

    /** Android's own Bluetooth music service: when the unit plays phone music through it, it has the song name. */
    private var bt: MediaBrowser? = null
    private val btNames = listOf(
        "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService",
        "com.android.bluetooth.a2dpsink.mbs.A2dpMediaBrowserService"
    )
    private var btTries = 0
    private fun connectBt(idx: Int = 0) {
        if (idx >= btNames.size || controller != null) return
        if (idx == 0) {
            if (btTries >= 3) return
            btTries++
            try { bt?.disconnect() } catch (e: Exception) {}
            bt = null
        }
        try {
            val comp = ComponentName("com.android.bluetooth", btNames[idx])
            var b: MediaBrowser? = null
            b = MediaBrowser(this, comp, object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    Errors.seen(this@MediaListener, "mediaSeen", "bt-service:" + btNames[idx].substringAfterLast('.'))
                    try {
                        val c = MediaController(this@MediaListener, b!!.sessionToken)
                        if (controller == null) pick(listOf(c))
                    } catch (e: Exception) { Errors.add(this@MediaListener, "bt music: " + e.message) }
                }
                override fun onConnectionFailed() { connectBt(idx + 1) }
            }, null)
            bt = b
            b.connect()
        } catch (e: Exception) { connectBt(idx + 1) }
    }

    /** Something is playing but no app tells us what: still show it, so the controls are there. */
    private val main = Handler(Looper.getMainLooper())
    private var lastGeneric = false
    private var quietSince = 0L
    private var wasActive = false
    private val watch = object : Runnable {
        override fun run() {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            val active = am.isMusicActive
            if (active) quietSince = 0L else if (quietSince == 0L) quietSince = System.currentTimeMillis()
            if (active && !wasActive) btTries = 0
            wasActive = active
            if (lastPlain != null && controller == null && quietSince > 0 && System.currentTimeMillis() - quietSince > 10000) {
                lastPlain = null
                lastGeneric = false
                clearNow()
            }
            if (controller == null && lastPlain == null) {
                if (active != lastGeneric) {
                    lastGeneric = active
                    val o = JSONObject().put("title", "").put("generic", true).put("playing", active).put("app", "bt")
                    Hub.lastNow = o.toString()
                    Hub.js("window.setNowPlaying&&setNowPlaying($o)")
                }
                if (active && bt?.isConnected != true) connectBt()
            }
            main.postDelayed(this, 2000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        main.postDelayed(watch, 1500)
        connectBt()
        val f = IntentFilter()
        for (a in listOf(
            "com.tw.music.action.musicinfo", "com.tw.bt.action.music_info", "com.tw.bt.music.info", "com.tw.music.update",
            "com.dofun.bt.music", "com.dofun.btmusic.info", "com.dofun.music.info", "com.syu.music.info", "com.syu.bt.music",
            "com.microntek.music.report", "com.microntek.bt.music", "com.goodocom.gocsdk.music", "com.nwd.bt.music",
            "android.intent.action.MUSIC_INFO", "com.android.music.musicservicecommand", "com.ts.bt.music.info",
            "com.android.music.metachanged", "com.android.music.playstatechanged", "com.spotify.music.metadatachanged",
            "com.htc.music.metachanged", "com.sec.android.app.music.metachanged", "com.miui.player.metachanged",
            "com.android.bluetooth.a2dp-sink.metachanged", "android.bluetooth.avrcp-controller.profile.action.TRACK_EVENT"
        )) f.addAction(a)
        try { ContextCompat.registerReceiver(this, metaReceiver, f, ContextCompat.RECEIVER_EXPORTED) } catch (e: Exception) {}
    }

    override fun onDestroy() {
        main.removeCallbacks(watch)
        try { bt?.disconnect() } catch (e: Exception) {}
        try { unregisterReceiver(metaReceiver) } catch (e: Exception) {}
        super.onDestroy()
    }

    override fun onListenerDisconnected() {
        try { msm?.removeOnActiveSessionsChangedListener(sessions) } catch (e: Exception) {}
        controller?.unregisterCallback(cb)
        controller = null
        super.onListenerDisconnected()
    }

    private fun pick(list: List<MediaController>?) {
        list?.forEach { Errors.seen(this, "mediaSeen", "session:" + it.packageName) }
        val c = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (c != null && controller != null && c.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(cb)
        controller = c
        c?.registerCallback(cb)
        if (c == null) { if (lastPlain == null) clearNow() } else push()
    }

    private fun push() {
        val c = controller ?: return
        val m = c.metadata
        val st = c.playbackState
        val o = JSONObject()
        val title = m?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val artist = m?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        o.put("title", title)
        o.put("artist", artist)
        val playing = st?.state == PlaybackState.STATE_PLAYING
        o.put("playing", playing)
        o.put("app", c.packageName)
        val dur = m?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        if (dur > 0 && st != null) {
            // where the song is right now, not when the app last reported it
            var p = st.position
            if (playing && st.lastPositionUpdateTime > 0) p += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
            o.put("dur", dur / 1000.0)
            o.put("pos", p.coerceIn(0L, dur) / 1000.0)
        }
        // the cover of the song, sent once per song
        val key = c.packageName + "|" + title + "|" + artist
        if (key != artKey) {
            artKey = key
            val bmp = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            artData = if (bmp != null) jpeg(bmp) else ""
            // no cover from the app (common with Apple Music from the iPhone over Bluetooth): look it up by name
            if (artData.isEmpty() && title.isNotEmpty()) lookupArt(key, title, artist)
        }
        if (artData.isNotEmpty()) o.put("art", artData)
        // what plays next, when the app shares its queue
        val q = c.queue
        if (!q.isNullOrEmpty()) {
            val active = st?.activeQueueItemId ?: -1L
            val idx = q.indexOfFirst { it.queueId == active }
            val arr = org.json.JSONArray()
            for (item in q.drop(if (idx >= 0) idx + 1 else 0).take(3)) {
                arr.put(JSONObject().put("id", item.queueId).put("title", item.description.title?.toString() ?: "").put("artist", item.description.subtitle?.toString() ?: ""))
            }
            o.put("queue", arr)
        }
        send(o)
    }

    private fun lookupArt(key: String, title: String, artist: String) {
        Thread {
            try {
                val q = URLEncoder.encode("$title $artist".trim(), "UTF-8")
                val json = JSONObject(String(get("https://itunes.apple.com/search?term=$q&entity=song&limit=1"), Charsets.UTF_8))
                val res = json.optJSONArray("results")
                val url = res?.optJSONObject(0)?.optString("artworkUrl100", "")?.replace("100x100bb", "600x600bb") ?: ""
                if (url.isNotEmpty()) {
                    val bytes = get(url)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        val data = jpeg(bmp)
                        Handler(Looper.getMainLooper()).post {
                            if (artKey == key) {
                                artData = data
                                val lp = lastPlain
                                if (controller != null) push()
                                else if (lp != null) pushPlain(lp[0] as String, lp[1] as String, lp[2] as String, lp[3] as Boolean)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
            }
        }.start()
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 10000
        return try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
    }

    private fun jpeg(src: Bitmap): String = try {
        val size = 360
        val b = Bitmap.createScaledBitmap(src, size, size, true)
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 85, out)
        "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    } catch (e: Exception) {
        ""
    }
}
