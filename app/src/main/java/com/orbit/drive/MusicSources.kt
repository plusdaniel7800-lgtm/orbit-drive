package com.orbit.drive

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * What is playing, from every place that can tell, side by side:
 *  1. media sessions (ZLINK/TLINK CarPlay, Spotify, the unit's players) — from MediaListener, needs notification access
 *  2. Android's own Bluetooth music service (A2DP sink / AVRCP) — works without notification access
 *  3. song broadcasts of the unit's maker and Chinese Bluetooth stacks (Topway com.tw.*, GOC, Dofun, Microntek…) — no access needed
 *  4. the text of a Bluetooth player's notification — from MediaListener
 *  0. (first) the question Topway's own Bluetooth app answers: "which song?" — asked every 2 seconds, no access needed
 *  5. nothing names the song but sound is playing: "music from the phone" with the media keys
 * Sources 1–2 give a controller (play/pause/next work through it); 3–4 only give the name, and the keys go as media keys.
 * Every source fails on its own: an error is written down and the others carry on.
 */
object MusicSources {
    private lateinit var app: Context
    private var started = false
    private val main = Handler(Looper.getMainLooper())

    /** The player we follow and control (from a session or the Bluetooth service). */
    @Volatile var controller: MediaController? = null
        private set
    private var ctrlSrc = ""

    /** Plain sources, in priority order: a maker broadcast carries the artist, a notification often does not. */
    private val PLAIN = listOf("ask", "broadcast", "notification")
    private val plain = HashMap<String, Track>()
    private var plainPlaying = true
    private var plainShown: Track? = null

    // ---------- the unit check: what each source has done on this unit ----------
    private val LABELS = linkedMapOf(
        "ask" to "מוזיקה · שאלה לבלוטות' של המכשיר",
        "session" to "מוזיקה · סשן מדיה (CarPlay, Spotify)",
        "bt-service" to "מוזיקה · בלוטות' של אנדרואיד",
        "broadcast" to "מוזיקה · שידורי היצרן (Topway, GOC)",
        "notification" to "מוזיקה · טקסט מהתראת הנגן",
        "bt-state" to "מוזיקה · מצב נגינה מהבלוטות'",
        "topway" to "מוזיקה · שליטה דרך Topway",
        "keys" to "מוזיקה · מקשי מדיה (גיבוי)"
    )
    private val seenAt = HashMap<String, Long>()
    private val seenCount = HashMap<String, Int>()

    fun mark(id: String) {
        seenAt[id] = System.currentTimeMillis()
        seenCount[id] = (seenCount[id] ?: 0) + 1
    }

    /** One row per source: name, whether it ever worked here, and what it did. */
    fun report(): List<Triple<String, Boolean, String>> = LABELS.map { (id, label) ->
        val at = seenAt[id]
        when {
            id == "topway" -> Triple(label, Phone.ready(), (if (Phone.ready()) "זמין" else "לא זמין כרגע") + if (at != null) " · נשלח ${seenCount[id]} פעמים" else "")
            id == "keys" -> Triple(label, true, "זמין תמיד" + if (at != null) " · נשלח ${seenCount[id]} פעמים" else "")
            at == null -> Triple(label, false, "לא נקלט עדיין. הפעל שיר ובדוק שוב")
            else -> Triple(label, true, "${seenCount[id]} עדכונים · אחרון ${android.text.format.DateFormat.format("HH:mm", at)}")
        }
    }

    /** Topway's TWUtil is only looked for, never used: writing to it talks to the car's MCU. */
    fun twUtilPresent(): Boolean = try { Class.forName("android.tw.john.TWUtil"); true } catch (e: Throwable) { false }

    /** Starts the sources that need no special approval. Safe to call many times. */
    fun start(ctx: Context) {
        if (started) return
        started = true
        app = ctx.applicationContext
        try {
            val f = IntentFilter()
            for (a in BROADCASTS) f.addAction(a)
            ContextCompat.registerReceiver(app, metaReceiver, f, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) { Errors.add(app, "music broadcasts: " + e.message) }
        try {
            val f = IntentFilter().apply { addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED) }
            ContextCompat.registerReceiver(app, aclReceiver, f, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) { Errors.add(app, "bt watch: " + e.message) }
        // a new version of Orbit: forget what earlier versions wrote down about players, so the unit check shows today's truth
        val p = Prefs.get(app)
        if (p.getInt("seenFor", 0) != BuildConfig.VERSION_CODE)
            p.edit().putInt("seenFor", BuildConfig.VERSION_CODE).remove("mediaSeen").remove("notifSeen").remove("phoneSeen").remove("btSeen").remove("zlinkSeen").remove("reverseSeen").apply()
        try {
            ContextCompat.registerReceiver(app, askReceiver, IntentFilter(ASK_ANSWER), ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) { Errors.add(app, "song answers: " + e.message) }
        Phone.start(app)
        Zlink.start(app)
        learn()
        main.postDelayed(watch, 1500)
        connectBt()
    }

    // ---------- 1. media sessions (fed by MediaListener) ----------

    private val cb = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) { push() }
        override fun onMetadataChanged(metadata: MediaMetadata?) { push() }
        override fun onSessionDestroyed() {
            controller?.unregisterCallback(this)
            controller = null
            ctrlSrc = ""
            val list = MediaListener.activeSessions()
            if (list.isNullOrEmpty()) showPlainOrClear() else sessions(list)
        }
    }

    /** The list of active players changed (or MediaListener connected). */
    fun sessions(all: List<MediaController>?) {
        if (!started) return
        // Topway's Bluetooth app leaves old sessions behind with yesterday's song; once it answers questions, only the answers count
        val list = if (song.at > 0) all?.filter { it.packageName != TW_BT } else all
        list?.forEach { Errors.seen(app, "mediaSeen", "session:" + it.packageName) }
        val c = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (c == null) {
            if (ctrlSrc == "session") follow(null, "")
            return
        }
        // never swap a playing player for one that is not playing
        val playingNow = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
        if (playingNow && c.playbackState?.state != PlaybackState.STATE_PLAYING && c.sessionToken != controller?.sessionToken) return
        follow(c, "session")
    }

    /** A player posted a media notification with its session. */
    fun sessionToken(token: MediaSession.Token, pkg: String) {
        if (!started) return
        Errors.seen(app, "mediaSeen", "session:$pkg")
        if (pkg == TW_BT && song.at > 0) return
        val c = try { MediaController(app, token) } catch (e: Exception) { return }
        if (controller == null || c.playbackState?.state == PlaybackState.STATE_PLAYING) follow(c, "session")
    }

    /** A followed player that has a song right now (a CarPlay box often keeps a stopped player around after the phone left). */
    private fun controllerHasSong(): Boolean {
        val c = controller ?: return false
        // another player only paused while the phone is playing: the phone's song is the one to show
        if (c.playbackState?.state != PlaybackState.STATE_PLAYING && song.playing(SystemClock.elapsedRealtime())) return false
        return Rules.keepSong(c.playbackState?.state ?: 0, c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
    }

    private fun follow(c: MediaController?, src: String) {
        if (c != null && controller != null && c.sessionToken == controller?.sessionToken) return
        controller?.unregisterCallback(cb)
        controller = c
        ctrlSrc = src
        if (c == null) { showPlainOrClear(); return }
        c.registerCallback(cb, main)
        push()
    }

    // ---------- 2. Android's Bluetooth music service ----------

    private var bt: MediaBrowser? = null
    /** The two names Android has used, and whatever Bluetooth players this firmware declares itself. */
    private val btNames: List<ComponentName> by lazy {
        val known = listOf(
            ComponentName("com.android.bluetooth", "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService"),
            ComponentName("com.android.bluetooth", "com.android.bluetooth.a2dpsink.mbs.A2dpMediaBrowserService")
        )
        val found = try {
            app.packageManager.queryIntentServices(Intent("android.media.browse.MediaBrowserService"), 0).map { it.serviceInfo }
                .filter { it.packageName.contains("bluetooth") || it.packageName.startsWith("com.tw.") }.map { ComponentName(it.packageName, it.name) }
        } catch (e: Exception) { emptyList() }
        (found + known).distinct()
    }
    private var btTries = 0

    private fun connectBt(idx: Int = 0) {
        // CarPlay has the phone, or is on its way: leave the Bluetooth alone
        if (idx >= btNames.size || song.at > 0 || controllerHasSong() || Zlink.busy()) return
        if (idx == 0) {
            if (btTries >= 3) return
            btTries++
            try { bt?.disconnect() } catch (e: Exception) {}
            bt = null
        }
        try {
            var b: MediaBrowser? = null
            b = MediaBrowser(app, btNames[idx], object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    Errors.seen(app, "mediaSeen", "bt-service:" + btNames[idx].shortClassName)
                    try {
                        val c = MediaController(app, b!!.sessionToken)
                        if (!controllerHasSong()) follow(c, "bt-service")
                    } catch (e: Exception) { Errors.add(app, "bt music: " + e.message) }
                }
                override fun onConnectionFailed() { Errors.seen(app, "btSeen", btNames[idx].className.substringAfterLast('.') + " x"); connectBt(idx + 1) }
            }, null)
            bt = b
            b.connect()
        } catch (e: Exception) { connectBt(idx + 1) }
    }

    // ---------- 0. the question Topway's Bluetooth app answers ----------

    const val TW_BT = "com.tw.bt"
    private const val ASK = "com.unisound.intent.action.GET_ID3_INFO"
    private const val ASK_ANSWER = "com.unisound.intent.action.SEND_ID3_INFO"
    private val song = SongWatch()
    private var topwayBt: Boolean? = null
    private var sentAt = 0L

    fun hasTopwayBt(): Boolean = topwayBt ?: (try { app.packageManager.getPackageInfo(TW_BT, 0); true } catch (e: Exception) { false }).also { topwayBt = it }

    /** The phone's song is moving right now: it is certainly connected. */
    fun songMoves(): Boolean = song.moves && song.playing(SystemClock.elapsedRealtime())

    /** For the unit check: what the Bluetooth app answered. */
    fun askReport(): String = if (!hasTopwayBt()) "אין במכשיר הזה" else if (song.at == 0L) "נשאלה, עוד לא ענתה" else "ענתה: ${song.title} · ${song.artist} · ${song.posMs / 1000} מתוך ${song.durMs / 1000} שניות"

    private val askReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try {
                val t = Rules.cleanSong(i.getStringExtra("musicTitle"))
                if (t.isEmpty()) return
                if (controller?.packageName == TW_BT) follow(null, "")
                song.answer(t, Rules.cleanSong(i.getStringExtra("musicArtist")), i.getIntExtra("musicProgress", 0), i.getIntExtra("musicDuration", 0), SystemClock.elapsedRealtime())
                mark("ask")
                songTick()
            } catch (e: Exception) { Errors.add(app, "song answer: " + e.message) }
        }
    }

    /** Shows the phone's song: at once when it or play/pause changes, and every 10 seconds to keep the time right. */
    private fun songTick() {
        val now = SystemClock.elapsedRealtime()
        if (!song.fresh(now)) return
        // the app remembers the last song also with no phone around
        val playing = if (song.moves) song.playing(now) else heard()
        val link = Phone.linked()
        if (link == false || (link == null && !playing && plainShown?.src != "ask")) { if (plain.remove("ask") != null && !controllerHasSong()) showPlainOrClear(); return }
        val t = Track(song.title, song.artist, "bt", "ask")
        val changed = plain["ask"] != t || (plainShown?.src == "ask" && plainPlaying != playing)
        plain["ask"] = t
        if (controllerHasSong() || (!changed && plainShown == t && now - sentAt < 10_000)) return
        plainPlaying = playing
        sentAt = now
        showPlainOrClear()
    }

    /** The unit itself says the phone started or paused its music. */
    fun phonePlays(on: Boolean) {
        phonePlaying = on
        song.assume(on, SystemClock.elapsedRealtime())
        mark("bt-state")
        songTick()
    }

    // ---------- 3. maker and Chinese Bluetooth broadcasts ----------

    private const val A2DP_STATE = "android.bluetooth.a2dpsink.profile.action.PLAYING_STATE_CHANGED"

    private val BROADCASTS = listOf(
        "com.tw.music.action.musicinfo", "com.tw.bt.action.music_info", "com.tw.bt.music.info", "com.tw.music.update",
        "com.tw.bt.music.update", "com.tw.music.action.update", "com.tw.btmusic.info",
        "com.dofun.bt.music", "com.dofun.btmusic.info", "com.dofun.music.info", "com.syu.music.info", "com.syu.bt.music",
        "com.microntek.music.report", "com.microntek.bt.music", "com.goodocom.gocsdk.music", "com.goodocom.gocsdk.music.info",
        "com.gocsdk.music.info", "com.goc.bt.music.info", "com.nwd.bt.music",
        "android.intent.action.MUSIC_INFO", "com.android.music.musicservicecommand", "com.ts.bt.music.info",
        "com.android.music.metachanged", "com.android.music.playstatechanged", "com.spotify.music.metadatachanged",
        "com.htc.music.metachanged", "com.sec.android.app.music.metachanged", "com.miui.player.metachanged",
        "com.android.bluetooth.a2dp-sink.metachanged", "android.bluetooth.avrcp-controller.profile.action.TRACK_EVENT",
        // Topway: the phone's own answer about the song, the USB player, and whether the phone's music is running
        "com.android.getelementattrrsp", "com.tw.music.info", A2DP_STATE
    )

    /** Song messages found inside the maker's own apps on this unit (see Rules.musicActions). */
    @Volatile var learned: Set<String> = emptySet()
        private set

    /** Reads the maker's music, Bluetooth and CarPlay apps once per version of them, and listens to every song message named there. */
    private fun learn() = Thread {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST)
            val pk = app.packageManager.getInstalledPackages(0).filter { p ->
                val n = p.packageName.lowercase()
                n == "com.android.bluetooth" || n.startsWith("com.zjinnova") ||
                    (listOf("com.tw.", "com.dofun.", "com.goodocom", "com.gocsdk").any { n.startsWith(it) } && listOf("bt", "bluetooth", "music", "launcher", "media", "service", "goc").any { n.contains(it) })
            }
            val stamp = pk.map { it.packageName + it.lastUpdateTime }.sorted().joinToString("|").hashCode()
            val p = Prefs.get(app)
            val set = if (p.getInt("learnedFor", 0) == stamp) p.getStringSet("learned", emptySet()) ?: emptySet() else {
                val out = LinkedHashSet<String>()
                for (k in pk) try {
                    java.util.zip.ZipFile(k.applicationInfo.sourceDir).use { z ->
                        for (e in z.entries()) if (e.name.startsWith("classes") && e.name.endsWith(".dex") && e.size < 16_000_000L)
                            out += Rules.musicActions(z.getInputStream(e).use { it.readBytes() })
                    }
                } catch (e: Throwable) { Errors.add(app, "learn ${k.packageName}: " + e.message) }
                val s = out.take(80).toSet()
                p.edit().putInt("learnedFor", stamp).putStringSet("learned", s).apply()
                s
            }
            learned = set
            val more = set - BROADCASTS.toSet()
            if (more.isNotEmpty()) main.post {
                try {
                    val f = IntentFilter()
                    for (a in more) f.addAction(a)
                    ContextCompat.registerReceiver(app, metaReceiver, f, ContextCompat.RECEIVER_EXPORTED)
                } catch (e: Exception) { Errors.add(app, "learned broadcasts: " + e.message) }
            }
        } catch (e: Throwable) { Errors.add(app, "learn: " + e.message) }
    }.start()

    private val metaReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try {
                val ex = i.extras
                if (ex != null) Errors.seen(app, "mediaSeen", "broadcast:" + i.action + " [" + ex.keySet().joinToString(",") + "]")
                if (i.action == A2DP_STATE) {
                    phonePlaying = when (i.getIntExtra("android.bluetooth.profile.extra.STATE", -1)) { 10 -> true; 11 -> false; else -> return }
                    mark("bt-state")
                    song.assume(phonePlaying == true, SystemClock.elapsedRealtime())
                    if (plainShown != null && !controllerHasSong()) { plainPlaying = phonePlaying == true; showPlainOrClear() }
                    return
                }
                if (ex == null) return
                @Suppress("DEPRECATION") val texts = ex.keySet().mapNotNull { k -> (ex.get(k) as? CharSequence)?.let { k to it.toString() } }.toMap()
                    // in a message we only learned about, a bare "name" may be anything
                    .let { if (i.action in BROADCASTS) it else it - "name" }
                val (title, artist) = Rules.songFrom(texts) ?: return
                val usb = i.action == "com.tw.music.info"
                val playing = if (i.hasExtra("playing")) i.getBooleanExtra("playing", true) else if (i.hasExtra("isPlaying")) i.getBooleanExtra("isPlaying", true) else if (usb) true else phonePlaying ?: true
                fromPlain(Track(title, artist, if (i.action == "com.android.getelementattrrsp") "bt" else i.action ?: "", "broadcast"), playing)
            } catch (e: Exception) { Errors.add(app, "music broadcast: " + e.message) }
        }
    }

    /** Whether the phone is sending music over Bluetooth (null: the unit never said). */
    private var phonePlaying: Boolean? = null

    /** Whether something is playing now, as far as the plain sources know. */
    fun plainIsPlaying(): Boolean = if (plainShown?.src == "ask") plainPlaying else heard()
    private fun heard(): Boolean = phonePlaying ?: (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive

    /** The music on now comes from the phone over plain Bluetooth (not CarPlay, not the USB player). */
    fun fromPhone(): Boolean = phonePlaying == true || plainShown?.let { (it.src == "broadcast" || it.src == "ask") && it.app != "com.tw.music.info" } == true

    /** Music with no name, while the unit says the phone is connected and it is not CarPlay: the phone's own Bluetooth music. */
    fun namelessFromPhone(): Boolean = plainShown == null && Phone.linked() == true && !Zlink.busy()

    /** The player that takes orders directly: one with a song. Topway's Bluetooth app shows itself as a player but ignores them. */
    fun direct(): MediaController? = controller?.takeIf { it.packageName != TW_BT && controllerHasSong() }

    /** A button was pressed: show the result at once; the unit's own event corrects it if needed. */
    fun assumePlaying(on: Boolean) {
        phonePlaying = on
        song.assume(on, SystemClock.elapsedRealtime())
        if (plainShown != null && !controllerHasSong()) { plainPlaying = on; showPlainOrClear() }
    }

    /** The unit's Bluetooth says the phone came or left. */
    fun phoneChanged(on: Boolean) {
        btTries = 0
        if (on) { connectBt(); return }
        phonePlaying = null
        song.clear()
        plain.clear()
        if (ctrlSrc == "bt-service") follow(null, "") else if (!controllerHasSong()) showPlainOrClear()
    }

    // ---------- 4. notification text (fed by MediaListener) ----------

    fun notificationText(title: String, text: String, pkg: String) {
        if (!started || !Rules.isMusicSource(pkg)) return
        Errors.seen(app, "mediaSeen", "notification:$pkg")
        // only while sound plays: the Bluetooth app also posts notifications that are not songs (file transfers, pairing)
        if (!(app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).isMusicActive) return
        fromPlain(Track(title, text, pkg, "notification"), true)
    }

    fun notificationGone(pkg: String) {
        if (!started) return
        val t = plain["notification"] ?: return
        if (t.app == pkg) {
            plain.remove("notification")
            if (!controllerHasSong()) showPlainOrClear()
        }
    }

    // ---------- choosing and sending ----------

    private fun fromPlain(t: Track, playing: Boolean) {
        if (t.title.isBlank()) return
        mark(t.src)
        plain[t.src] = t
        plainPlaying = playing
        if (!controllerHasSong()) showPlainOrClear()
    }

    private fun showPlainOrClear() {
        val t = Rules.pickTrack(PLAIN.map { plain[it] })
        if (t == null) {
            if (plainShown != null || Hub.lastNow != null) clearNow()
            plainShown = null
            return
        }
        plainShown = t
        val o = JSONObject().put("title", t.title).put("artist", t.artist).put("playing", plainPlaying).put("app", t.app)
        if (t.src == "ask" && song.durMs > 0) o.put("dur", song.durMs / 1000.0).put("pos", song.posMs.coerceAtMost(song.durMs) / 1000.0)
        val key = "${t.app}|${t.title}|${t.artist}"
        if (key != artKey) newSong(key, t.title, t.artist, null)
        if (artData.isNotEmpty()) o.put("art", artData)
        send(o)
    }

    private var artKey = ""
    private var artData = ""
    private var artSent = ""
    /** The cover came from the player itself: better than one looked up by name. */
    private var artOwn = false
    private var artPrint = 0
    /** For the unit check: where the cover of this song came from, or why there is none. */
    @Volatile var coverState = "עוד לא היה שיר"
        private set
    fun hasCover(): Boolean = artData.isNotEmpty()
    /** Covers already found, by name and singer: going back to a song shows it at once, also without internet. */
    private val covers = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?): Boolean = size > 40
    }

    /** Another song: a cover found before, or a search for one. link: an address the player gave for the picture. */
    private fun newSong(key: String, title: String, artist: String, link: String?) {
        artKey = key
        artOwn = false
        artData = covers["$title|$artist"] ?: ""
        coverState = if (artData.isEmpty()) "מחפש" else "נמצאה קודם"
        if (artData.isEmpty()) lookupArt(key, title, artist, link, 0)
    }

    /** Sends the song to both screens; the cover only when it changed (it is big). */
    private fun send(o: JSONObject) {
        Hub.lastNow = o.toString()
        val mark = artKey + artData.hashCode()
        val out = if (o.has("art") && mark == artSent) JSONObject(o.toString()).apply { remove("art") } else o
        if (o.has("art")) artSent = mark
        Hub.js("window.setNowPlaying&&setNowPlaying($out)")
    }

    private fun clearNow() {
        artSent = ""
        lastGeneric = false
        Hub.lastNow = null
        Hub.js("window.setNowPlaying&&setNowPlaying(null)")
    }

    private fun push() {
        val c = controller ?: return
        val m = c.metadata
        val st = c.playbackState
        val title = m?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val artist = m?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: m?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""
        // stopped, or the song name is gone: the phone left. Hand over to the plain sources, or clear.
        if (!controllerHasSong()) {
            showPlainOrClear()
            return
        }
        mark(ctrlSrc)
        val o = JSONObject()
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
        val key = c.packageName + "|" + title + "|" + artist
        // no cover from the app (common with Apple Music from the iPhone over Bluetooth): look it up by name
        if (key != artKey) newSong(key, title, artist, listOf(MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI).firstNotNullOfOrNull { k -> m?.getString(k)?.takeIf { it.isNotEmpty() } })
        // players often send the name first and the picture a moment later: looked at every time, not only when the song changes
        val bmp = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: m?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val print = if (bmp != null && bmp.width >= 48) fingerprint(bmp) else 0
        if (bmp != null && print != 0 && !(artOwn && print == artPrint)) jpeg(bmp).takeIf { it.isNotEmpty() }?.let {
            artPrint = print
            artData = it
            artOwn = true
            coverState = "מהנגן עצמו"
        }
        if (artData.isNotEmpty()) o.put("art", artData)
        val q = c.queue
        if (!q.isNullOrEmpty()) {
            val active = st?.activeQueueItemId ?: -1L
            val idx = q.indexOfFirst { it.queueId == active }
            val arr = JSONArray()
            for (item in q.drop(if (idx >= 0) idx + 1 else 0).take(3)) {
                arr.put(JSONObject().put("id", item.queueId).put("title", item.description.title?.toString() ?: "").put("artist", item.description.subtitle?.toString() ?: ""))
            }
            o.put("queue", arr)
        }
        send(o)
    }

    // ---------- the phone itself: connected or gone ----------

    /** Names of connected Bluetooth devices (the phone), by address. */
    private val connected = LinkedHashMap<String, String>()

    fun phoneName(): String {
        if (connected.isEmpty()) connected.putAll(Phone.connectedNames(app))
        return connected.values.lastOrNull { it.isNotEmpty() } ?: if (Phone.connected == true) "הטלפון" else ""
    }

    private val aclReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            try {
                @Suppress("DEPRECATION") val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                if (i.action == BluetoothDevice.ACTION_ACL_CONNECTED) {
                    connected[d.address] = (try { d.name } catch (e: SecurityException) { null }) ?: ""
                    btTries = 0
                    return
                }
                connected.remove(d.address)
                // the phone left: whatever came over Bluetooth is no longer playing. CarPlay sessions clear themselves (keepSong).
                plain.clear()
                plainShown = null
                song.clear()
                if (ctrlSrc == "bt-service") follow(null, "")
                else if (!controllerHasSong()) clearNow()
                try { bt?.disconnect() } catch (e: Exception) {}
                bt = null
            } catch (e: Exception) { Errors.add(app, "bt watch: " + e.message) }
        }
    }

    // ---------- 5. sound with no name: keep the controls on screen ----------

    private var lastGeneric = false
    private var quietSince = 0L
    private var wasActive = false

    private val watch = object : Runnable {
        override fun run() {
            try {
                val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val active = am.isMusicActive
                if (active) quietSince = 0L else if (quietSince == 0L) quietSince = System.currentTimeMillis()
                if (active && !wasActive) btTries = 0
                wasActive = active
                // a name from a plain source, and then 10 s of silence: the song is over
                // (while the phone is still connected the name stays, paused, so play can be pressed again)
                if (hasTopwayBt()) app.sendBroadcast(Intent(ASK).setPackage(TW_BT))
                if (plainShown?.src == "ask" && song.fresh(SystemClock.elapsedRealtime())) songTick()
                else if (plainShown != null && !controllerHasSong() && Phone.connected == true && quietSince > 0) {
                    if (plainPlaying && phonePlaying != true && System.currentTimeMillis() - quietSince > 4000) { plainPlaying = false; showPlainOrClear() }
                } else if (plainShown != null && !controllerHasSong() && quietSince > 0 && System.currentTimeMillis() - quietSince > 10000) {
                    plain.clear()
                    plainShown = null
                    clearNow()
                }
                if (!controllerHasSong() && plainShown == null) {
                    if (active != lastGeneric) {
                        lastGeneric = active
                        val o = JSONObject().put("title", "").put("generic", true).put("playing", active).put("app", "bt").put("device", phoneName())
                        Hub.lastNow = o.toString()
                        Hub.js("window.setNowPlaying&&setNowPlaying($o)")
                    }
                    if (active && bt?.isConnected != true) connectBt()
                }
            } catch (e: Exception) { Errors.add(app, "music watch: " + e.message) }
            main.postDelayed(this, 2000)
        }
    }

    // ---------- covers ----------

    /** Looks for the cover away from the main thread. No internet yet (the car has just started): again a little later, while the song is the same. */
    private fun lookupArt(key: String, title: String, artist: String, link: String?, tries: Int) {
        if (title.isBlank()) return
        Thread {
            var offline = false
            val data = try {
                (link?.let { fromLink(it) } ?: fromCatalogue(title, artist))?.let { jpeg(it) } ?: ""
            } catch (e: Exception) { offline = true; "" }
            main.post {
                if (data.isNotEmpty()) covers["$title|$artist"] = data
                if (artKey != key || artOwn) return@post
                if (data.isNotEmpty()) {
                    artData = data
                    coverState = "מהאינטרנט"
                    if (controllerHasSong()) push() else if (plainShown != null) showPlainOrClear()
                } else if (offline && tries < 60) {
                    coverState = "אין אינטרנט במכשיר. מנסה שוב"
                    main.postDelayed({ if (artKey == key && !artOwn && artData.isEmpty()) lookupArt(key, title, artist, link, tries + 1) }, Rules.coverWait(tries))
                } else coverState = if (offline) "אין אינטרנט במכשיר" else "לא נמצאה תמונה לשיר הזה"
            }
        }.start()
    }

    /** The picture behind an address the player gave: inside the unit, or on the internet. */
    private fun fromLink(link: String): Bitmap? = try {
        val bytes = if (link.startsWith("https://")) get(link) else if (link.startsWith("content://")) app.contentResolver.openInputStream(android.net.Uri.parse(link))?.use { it.readBytes() } else null
        bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    } catch (e: Exception) { null }

    /** Apple's public catalogue, first the Israeli one (Hebrew names). Throws when there is no internet. */
    private fun fromCatalogue(title: String, artist: String): Bitmap? {
        for (q in Rules.coverQueries(title, artist)) for (land in listOf("il", "us")) {
            val json = JSONObject(String(get("https://itunes.apple.com/search?term=${URLEncoder.encode(q, "UTF-8")}&entity=song&limit=8&country=$land"), Charsets.UTF_8))
            val all = json.optJSONArray("results") ?: continue
            val list = (0 until all.length()).mapNotNull { all.optJSONObject(it) }.filter { it.optString("artworkUrl100", "").isNotEmpty() }
            val n = Rules.pickCover(list.map { it.optString("trackName", "") to it.optString("artistName", "") }, title, artist)
            if (n < 0) continue
            val bytes = get(list[n].optString("artworkUrl100", "").replace("100x100bb", "600x600bb"))
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it }
        }
        return null
    }

    private fun get(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 6000
        c.readTimeout = 10000
        return try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
    }

    /** The same picture again (a player may report every second) is not packed again. */
    private fun fingerprint(b: Bitmap): Int = try {
        var h = b.width * 31 + b.height
        for (i in 1..4) for (j in 1..4) h = h * 31 + b.getPixel(b.width * i / 5, b.height * j / 5)
        if (h == 0) 1 else h
    } catch (e: Exception) { 1 }

    private fun jpeg(src: Bitmap): String = try {
        val b = Bitmap.createScaledBitmap(src, 360, 360, true)
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 85, out)
        "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    } catch (e: Exception) {
        ""
    }
}
