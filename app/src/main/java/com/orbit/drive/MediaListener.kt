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
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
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

    private val cb = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { push() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { push() }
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

    override fun onListenerDisconnected() {
        try { msm?.removeOnActiveSessionsChangedListener(sessions) } catch (e: Exception) {}
        controller?.unregisterCallback(cb)
        controller = null
        super.onListenerDisconnected()
    }

    private fun pick(list: List<MediaController>?) {
        val c = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (c != null && controller != null && c.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(cb)
        controller = c
        c?.registerCallback(cb)
        push()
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
        Hub.lastNow = o.toString()
        Hub.js("window.setNowPlaying&&setNowPlaying($o)")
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
                                push()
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
