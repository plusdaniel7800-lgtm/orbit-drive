package com.orbit.drive

/**
 * The app's decisions, kept free of Android so they can be tested on the computer (RulesTest).
 * Everything here is pure: same input, same answer.
 */
object Rules {
    private const val HOUR = 3_600_000L

    /** The bar goes over whatever app is now in front, except a settings screen Orbit itself opened,
     *  and never when the screen is off or Orbit is closing. */
    fun barAllowed(ownSettingsOpen: Boolean, screenOn: Boolean, finishing: Boolean): Boolean =
        !ownSettingsOpen && screenOn && !finishing

    /**
     * Whether the bar belongs on the screen right now; asked every few seconds, so the bar comes back whatever took it away.
     * settingsAgeMs: how long ago Orbit opened a settings screen (-1: none is open). The bar stays away from it for 90 seconds only,
     * because nobody tells Orbit when the user goes from there straight to another app.
     */
    fun barShouldShow(orbitInFront: Boolean, settingsAgeMs: Long, screenOn: Boolean, reversing: Boolean): Boolean =
        !orbitInFront && screenOn && !reversing && settingsAgeMs !in 0 until 90_000L

    /** The car is in reverse since atMs (0: it is not). Forgotten after 5 minutes, in case the end was never reported. */
    fun reversing(atMs: Long, nowMs: Long): Boolean = atMs > 0 && nowMs - atMs in 0 until 5 * 60_000L

    /**
     * The car was started again since Orbit last looked: the unit booted (its boot count changed, or its sleep total went back to the start),
     * or it was in deep sleep for a minute or more. sleptMs: how long the unit has slept since its last boot.
     */
    fun newDrive(bootNow: Int, bootThen: Int, sleptNowMs: Long, sleptThenMs: Long): Boolean =
        bootNow != bootThen || sleptNowMs - sleptThenMs >= 60_000L || sleptNowMs < sleptThenMs - 5_000L

    /** The number of Topway's general action (a Bundle in, answers through onExtendedInterface): from the service itself, else as published for this version. */
    fun xtExtended(table: Map<String, Int>, version: String): Int? =
        table.entries.firstOrNull { it.key.contains("extendedInterface", true) }?.value ?: if (version.contains("2022.02.17")) 67 else null

    private val NO_NAME = setOf("null", "unknown", "not provided", "<unknown>", "n/a")
    /** A song or artist as the Bluetooth app says it; its filler words for "nothing" become empty. */
    /**
     * What to ask the cover catalogue, best first: the full name, then without what players add to it (guests, "Remastered", "Official Video").
     */
    fun coverQueries(title: String, artist: String): List<String> {
        val t = title.trim()
        val short = t.replace(Regex("[(\\[][^)\\]]*[)\\]]"), " ").replace(Regex("(?i)\\s(feat|ft)\\.?\\s.*$"), " ").replace(Regex("\\s[-–|]\\s.*$"), " ").replace(Regex("\\s+"), " ").trim()
        val who = artist.split(Regex("(?i)\\s*(,|&|;|/|\\sfeat\\.?\\s|\\sft\\.?\\s)\\s*"))[0].trim()
        return listOf("$t $artist", "$short $who").map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    /** Which answer is this song: the same singer and name, else the same singer, else the same name; -1: none of them. found: name to singer. */
    fun pickCover(found: List<Pair<String, String>>, title: String, artist: String): Int {
        fun k(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        fun like(a: String, b: String): Boolean { val x = k(a); val y = k(b); return x.isNotEmpty() && y.isNotEmpty() && (x.contains(y) || y.contains(x)) }
        val both = found.indexOfFirst { like(it.first, title) && like(it.second, artist) }
        if (both >= 0) return both
        val who = found.indexOfFirst { like(it.second, artist) }
        return if (who >= 0) who else found.indexOfFirst { like(it.first, title) }
    }

    /** How long to wait before looking for a cover again when there was no internet: longer each time, up to two minutes. */
    fun coverWait(tries: Int): Long = (10_000L shl tries.coerceIn(0, 4)).coerceAtMost(120_000L)

    fun cleanSong(s: String?): String = (s ?: "").trim().let { if (it.lowercase() in NO_NAME) "" else it }

    /** Orbit takes the maker's home screen's place again, but not in an endless fight: after 3 times within a minute it rests for 10 minutes. */
    fun mayReturn(times: List<Long>, nowMs: Long): Boolean =
        times.size < 3 || times[times.size - 1] - times[times.size - 3] > 60_000L || nowMs - times.last() > 10 * 60_000L

    /**
     * Android's own window for the navigation app. feature: the unit has free windows by itself; allowed: Android's switch for them is on, and
     * setAtBoot is the start of the unit in which Orbit switched it on (-1: not Orbit), because it only counts from the next one.
     * Where it never worked, a second try after a restart ends it: the first may only have met the app already open full screen
     * (failedAt: the start of the unit in which it failed). Where it did work, three failures in a row.
     */
    fun navWindow(on: Boolean, installed: Boolean, feature: Boolean, secure: Boolean, allowed: Boolean, setAtBoot: Int, boot: Int, fails: Int, worked: Boolean, failedAt: Int): String = when {
        !on -> "off"
        !installed -> "none"
        fails >= (if (worked) 3 else 2) -> "failed"
        !worked && fails > 0 && failedAt == boot -> "restart"
        feature -> "ready"
        !allowed -> if (secure) "restart" else "perm"
        setAtBoot == boot -> "restart"
        else -> "ready"
    }

    /**
     * Which window to use now: "tw" is Topway's own navigation window (no approval needed, so it is tried first), "own" is Android's;
     * empty: none. own: what navWindow says. On a TS10S, Android's window was refused to ordinary apps, so neither is taken for granted.
     */
    fun navWay(own: String, twFails: Int, twWorked: Boolean): String = when {
        own == "off" || own == "none" -> ""
        twFails < (if (twWorked) 3 else 1) -> "tw"
        own == "ready" -> "own"
        else -> ""
    }

    /**
     * Half a screen for the navigation app (Half.kt). direct: this Android lets an app open another one beside itself; before that only the
     * system divides the screen, and asking it needs the user's approval (service). Failures as in navWindow.
     */
    fun halfState(installed: Boolean, direct: Boolean, service: Boolean, fails: Int, worked: Boolean): String = when {
        !installed -> "none"
        fails >= (if (worked) 3 else 2) -> "failed"
        !direct && !service -> "access"
        else -> "ready"
    }

    /** Android's list of switched-on accessibility services, separated by colons. A service may be written there with its long or its short name. */
    fun hasService(list: String, long: String, short: String): Boolean = list.split(':').any { it.trim().equals(long, true) || it.trim().equals(short, true) }

    /** The same list with one more; what others switched on stays. */
    fun withService(list: String, id: String): String = (list.split(':').map { it.trim() }.filter { it.isNotEmpty() && it != "null" && it != id } + id).joinToString(":")

    /** Topway's window stands where the unit's own settings say (x, y, width, height in pixels): as parts of the screen, or null when they make no sense here. */
    fun navRect(p: List<String>, sw: Int, sh: Int): List<Double>? {
        val (x, y, w, h) = p.map { it.trim().toIntOrNull() ?: -1 }.takeIf { it.size == 4 } ?: return null
        if (x < 0 || y < 0 || w < sw / 5 || h < sh / 5 || x + w > sw || y + h > sh || (w > sw * .8 && h > sh * .8)) return null
        return listOf(x.toDouble() / sw, y.toDouble() / sh, w.toDouble() / sw, h.toDouble() / sh)
    }

    /** A missing approval (overlay, notification access) is asked for again, but not more than once an hour. */
    fun mayAskAgain(nowMs: Long, lastAskMs: Long): Boolean = nowMs - lastAskMs >= HOUR

    /** Words in a package name that mark a music or Bluetooth player (the unit's own, CarPlay boxes, Chinese BT stacks). */
    private val MUSIC_WORDS = listOf(
        "music", "btmusic", "bluetooth", "a2dp", "zlink", "tlink", "carplay", "carlink", "autokit",
        "audio", "media", "player", ".bt", "btmusic", "gocsdk", "goodocom"
    )

    /** An iPhone that shares its internet always gives out 172.20.10.x. gateway: as Android's DhcpInfo holds it (first number lowest). */
    fun isIphoneHotspot(gateway: Int): Boolean =
        (gateway and 0xFF) == 172 && (gateway shr 8 and 0xFF) == 20 && (gateway shr 16 and 0xFF) == 10

    /** CarPlay's state from ZLINK's own status messages: "" (never said), CONNECTING, CONNECTED or OFF. */
    fun linkState(before: String, status: String, mode: String?): String = when {
        status == "CONNECTED" -> "CONNECTED"
        status == "DISCONNECT" || mode == "none" -> "OFF"
        status.startsWith("MAIN_") || status.startsWith("PHONE_CALL") || before == "CONNECTED" || mode == null -> before
        else -> "CONNECTING"
    }

    private val ACTION_OWNERS = listOf("com.tw.", "com.dofun.", "com.goodocom.", "com.gocsdk.", "com.goc.", "com.zjinnova.", "com.android.")
    private val ACTION_WORDS = listOf("musicinfo", "music_info", "music.info", "btmusic", "metachanged", "metadata", "track", "elementattr", "id3", "songinfo", "song_info", "mediainfo", "media_info")

    /** Names of song messages found in the code of the maker's own apps, so Orbit can listen to the ones this firmware really uses. */
    fun musicActions(code: ByteArray): Set<String> {
        val out = LinkedHashSet<String>()
        var start = -1
        for (i in 0..code.size) {
            val c = if (i < code.size) code[i].toInt() else 0
            val ok = c in 97..122 || c in 65..90 || c in 48..57 || c == 46 || c == 95
            if (ok) { if (start < 0) start = i; continue }
            if (start >= 0 && i - start in 10..90) {
                val run = String(code, start, i - start, Charsets.ISO_8859_1)
                // the byte before the text is its length and may look like a letter
                val at = run.indexOf("com.")
                if (at in 0..1) {
                    val s = run.substring(at)
                    val low = s.lowercase()
                    if (ACTION_OWNERS.any { low.startsWith(it) } && ACTION_WORDS.any { low.contains(it) }) out += s
                }
            }
            start = -1
            if (out.size >= 60) break
        }
        return out
    }

    fun isMusicSource(pkg: String): Boolean {
        val p = pkg.lowercase()
        return MUSIC_WORDS.any { p.contains(it) }
    }

    /** A player's song stays on screen while it plays or is paused. Stopped, none (0), error (7) or no song name: clear it,
     *  which is what happens when the phone disconnects in the middle of a song. */
    fun keepSong(state: Int, title: String): Boolean =
        title.isNotBlank() && state != 0 && state != 1 && state != 7

    /** Several sources may know the song at once; the first one in priority order that has a name wins. */
    fun pickTrack(byPriority: List<Track?>): Track? = byPriority.firstOrNull { it != null && it.title.isNotBlank() }

    /** The spoken greeting: on every ignition, but not twice within 5 minutes (a quick stop, a screen flicker, a reload).
     *  A "last time" in the future means the clock jumped back: greet. */
    fun shouldGreet(nowMs: Long, lastMs: Long): Boolean = nowMs - lastMs >= 300_000L || lastMs > nowMs

    /** Words that find the unit's CarPlay app, in order. This unit's box is TLINK, shown by the firmware as ZLINK. */
    val CARPLAY = listOf("carplay", "tlink", "zlink", "carlink", "autokit", "carbit")

    fun isCarplay(pkgOrLabel: String): Boolean {
        val p = pkgOrLabel.lowercase()
        return CARPLAY.any { p.contains(it) }
    }

    /** The page's 10 equaliser bands (Hz). */
    private val EQ_HZ = doubleArrayOf(31.25, 62.5, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)

    /**
     * The unit's equaliser has its own bands (often 5). For one of them, centred at fcHz, the level in dB:
     * the page's curve read at that frequency (straight lines between bands, in octaves), plus the treble
     * setting faded in from 2 kHz (none) to 8 kHz (all of it). Never past ±12 dB.
     */
    fun eqLevel(pageDb: List<Double>, fcHz: Double, trebleDb: Double): Double {
        val x = kotlin.math.log2(fcHz.coerceIn(EQ_HZ.first(), EQ_HZ.last()))
        var v = pageDb.getOrElse(EQ_HZ.size - 1) { 0.0 }
        for (i in 0 until EQ_HZ.size - 1) {
            val a = kotlin.math.log2(EQ_HZ[i])
            val b = kotlin.math.log2(EQ_HZ[i + 1])
            if (x <= b) {
                val t = (x - a) / (b - a)
                v = pageDb.getOrElse(i) { 0.0 } * (1 - t) + pageDb.getOrElse(i + 1) { 0.0 } * t
                break
            }
        }
        val w = ((kotlin.math.log2(fcHz) - kotlin.math.log2(2000.0)) / 2.0).coerceIn(0.0, 1.0)
        return (v + trebleDb * w).coerceIn(-12.0, 12.0)
    }

    /** open-meteo's answer → what the page's setWeather takes: {"t","code","tomorrow":[max,code],"next":[max,code]}; null if unusable. */
    fun weatherFor(api: String): String? {
        val cur = Regex("\"current\"\\s*:\\s*\\{([^}]*)\\}").find(api)?.groupValues?.get(1) ?: return null
        val t = Regex("\"temperature_2m\"\\s*:\\s*(-?[0-9.]+)").find(cur)?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        val code = Regex("\"weather_code\"\\s*:\\s*([0-9]+)").find(cur)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val daily = Regex("\"daily\"\\s*:\\s*\\{(.*?)\\}").find(api)?.groupValues?.get(1) ?: ""
        fun arr(name: String) = Regex("\"$name\"\\s*:\\s*\\[([^\\]]*)\\]").find(daily)?.groupValues?.get(1)?.split(',')?.map { it.trim() } ?: emptyList()
        val max = arr("temperature_2m_max").map { it.toDoubleOrNull() }
        val codes = arr("weather_code").map { it.toIntOrNull() ?: 0 }
        fun day(i: Int): String = max.getOrNull(i)?.let { "[$it,${codes.getOrElse(i) { 0 }}]" } ?: "null"
        return "{\"t\":$t,\"code\":$code,\"tomorrow\":${day(1)},\"next\":${day(2)}}"
    }

    /** The same phone number written differently (050-…, +97250…) ends in the same 9 digits. */
    fun numberKey(number: String): String = number.filter { it.isDigit() }.takeLast(9)

    /** Contacts from several places, in priority order: one entry per number, the first name seen wins. */
    fun mergeContacts(lists: List<List<Pair<String, String>>>): List<Pair<String, String>> {
        val seen = HashSet<String>()
        val out = ArrayList<Pair<String, String>>()
        for (list in lists) for ((name, number) in list) {
            if (name.isBlank()) continue
            val k = numberKey(number)
            if (k.isEmpty() || !seen.add(k)) continue
            out += name.trim() to number.trim()
        }
        return out
    }

    /**
     * Reads a contacts file (.vcf, as phones and Bluetooth units export it: vCard 2.1, 3.0 or 4.0).
     * Gives one (name, number) pair per phone number, in file order. Handles folded lines,
     * quoted-printable text (Hebrew names from many phones) and cards that have only N: and no FN:.
     */
    fun parseVcf(text: String): List<Pair<String, String>> {
        // 1. unfold: a line starting with a space or tab continues the one before it
        val raw = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val lines = ArrayList<String>()
        for (l in raw) {
            if ((l.startsWith(" ") || l.startsWith("\t")) && lines.isNotEmpty()) lines[lines.size - 1] = lines.last() + l.substring(1)
            // quoted-printable soft line break: the line ends with '=' and goes on in the next one
            else if (lines.isNotEmpty() && lines.last().contains("QUOTED-PRINTABLE", true) && lines.last().endsWith("=")) lines[lines.size - 1] = lines.last().dropLast(1) + l
            else lines += l
        }
        val out = ArrayList<Pair<String, String>>()
        var fn = ""
        var n = ""
        val tels = ArrayList<String>()
        for (line in lines) {
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val head = line.substring(0, colon)
            val value = line.substring(colon + 1)
            val parts = head.split(';')
            val prop = parts[0].substringAfterLast('.').uppercase()
            val params = parts.drop(1).map { it.uppercase() }
            when (prop) {
                "BEGIN" -> { fn = ""; n = ""; tels.clear() }
                "FN" -> fn = vcfText(value, params)
                "N" -> {
                    val f = vcfText(value, params).split(';')
                    n = listOf(f.getOrElse(1) { "" }, f.getOrElse(2) { "" }, f.getOrElse(0) { "" }).filter { it.isNotBlank() }.joinToString(" ")
                }
                "TEL" -> value.trim().removePrefix("tel:").trim().let { if (it.any { c -> c.isDigit() }) tels += it }
                "END" -> {
                    val name = fn.ifBlank { n }.trim()
                    if (name.isNotEmpty()) for (t in tels) out += name to t
                    fn = ""; n = ""; tels.clear()
                }
            }
        }
        return out
    }

    // ---------- the bar over other apps ----------

    /** The screen's width in pixels: what Orbit's own window measured; some units report a wrong one (1920 for 1280) to the bar. */
    fun screenWidth(savedPx: Int, reportedPx: Int): Int = if (savedPx > 0) savedPx else reportedPx

    /** Width and height of the bar's window, in pixels. pct: the size chosen in the settings (60 to 130). */
    fun barBox(screenW: Int, pct: Int, mini: Boolean): IntArray {
        val s = screenW / 1280.0 * pct.coerceIn(60, 130) / 100.0
        return if (mini) intArrayOf((420 * s).toInt(), (100 * s).toInt()) else intArrayOf(screenW, (84 * s).toInt())
    }

    /**
     * How far above the bottom of the screen the bar sits. Topway units draw a strip of their own there (about 52 of 720)
     * and do not tell Android about it, so it covered the bar. A height the user chose always wins.
     */
    fun barLift(screenW: Int, userPx: Int?, topway: Boolean, liftedByAndroid: Boolean): Int {
        val units = userPx?.coerceIn(0, 200) ?: if (topway && !liftedByAndroid) 52 else 0
        return (units * screenW / 1280.0).toInt()
    }

    // ---------- songs, phone books and calls of the unit's maker ----------

    private val TITLE_KEYS = listOf("musicTitle", "trackTitle", "track", "title", "songname", "song", "music_name", "musicName", "id3_title", "name").map { it.lowercase() }
    /** "musicaArtist" is how Topway spells it. */
    private val ARTIST_KEYS = listOf("musicaArtist", "musicArtist", "artist", "singer", "artistname", "id3_artist").map { it.lowercase() }

    /** Song and artist from a broadcast's extras, whatever the maker called them; a file name when only the path is there. */
    fun songFrom(extras: Map<String, String>): Pair<String, String>? {
        val m = extras.entries.associate { it.key.lowercase() to it.value.trim() }
        fun first(keys: List<String>) = keys.firstNotNullOfOrNull { k -> m[k]?.takeIf { it.isNotEmpty() } }
        val title = first(TITLE_KEYS) ?: m["musicpath"]?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: return null
        return title to (first(ARTIST_KEYS) ?: "")
    }

    private val MAKERS = listOf("com.tw.", "com.goodocom", "com.gocsdk", "com.goc.", "com.dofun", "com.syu", "com.microntek", "com.nwd", "com.ts.", "com.zjinnova")
    private val BOOK_WORDS = setOf("bt", "btphone", "bluetooth", "phone", "phonebook", "contact", "contacts", "call", "calls", "calllog", "book", "pb", "pbap")

    /** A provider that may hold the Bluetooth phone book: only the maker's apps, and whole words (Facebook has "book" in it). */
    fun isPhoneBook(pkg: String, authority: String): Boolean =
        MAKERS.any { pkg.lowercase().startsWith(it) } && authority.lowercase().split('.', '_', '-').any { it in BOOK_WORDS }

    /** Topway's command service (com.tw.service.xt), call numbers as published for this version. */
    private val XT_2022 = mapOf(
        "registerTWCommandCallback" to 1, "unRegisterTWCommandCallback" to 2,
        "btCall" to 19, "btAccept" to 20, "btHangUP" to 21, "btPlayMusic" to 23, "btPre" to 24, "btNext" to 25,
        "btGetPhoneStatus" to 26, "btGetConnectedStatus" to 28, "getReverseStatus" to 52
    )

    /**
     * The call number of one of the service's actions. The service's own table (read from it) always wins; the published numbers
     * only for the version they were published for. Anything else: null, never a guess — other numbers close apps or the screen.
     */
    fun xtCode(name: String, table: Map<String, Int>, version: String): Int? = when {
        name !in XT_2022 -> null
        table.isNotEmpty() -> table[name]
        version.contains("2022.02.17") -> XT_2022[name]
        else -> null
    }

    /** The two texts of a Topway call event, in whatever order, as (number, name). */
    fun callParty(a: String?, b: String?): Pair<String, String> {
        val t = listOf(a, b).map { (it ?: "").trim() }
        fun isNumber(v: String) = Regex("\\+?[0-9*#]{3,16}").matches(v.filter { it !in " ()-" })
        val n = t.indexOfFirst { isNumber(it) }
        return if (n < 0) "" to (t.firstOrNull { it.isNotEmpty() } ?: "") else t[n] to t[1 - n]
    }
    private fun vcfText(value: String, params: List<String>): String {
        val qp = params.any { it == "QUOTED-PRINTABLE" || it == "ENCODING=QUOTED-PRINTABLE" }
        if (!qp) return value.replace("\\,", ",").replace("\\;", ";").replace("\\n", " ").replace("\\\\", "\\").trim()
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '=' && i + 2 < value.length && value.substring(i + 1, i + 3).all { it.isDigit() || it.uppercaseChar() in 'A'..'F' }) {
                bytes.write(value.substring(i + 1, i + 3).toInt(16)); i += 3
            } else {
                bytes.write(c.toString().toByteArray(Charsets.UTF_8)); i++
            }
        }
        val charset = params.firstOrNull { it.startsWith("CHARSET=") }?.substringAfter('=') ?: "UTF-8"
        return try { String(bytes.toByteArray(), charset(charset)).trim() } catch (e: Exception) { String(bytes.toByteArray(), Charsets.UTF_8).trim() }
    }
}

/** A song as one source reports it. src: which source (for the unit check). */
data class Track(val title: String, val artist: String, val app: String, val src: String)

/**
 * The phone's song as the unit's Bluetooth app answers when asked. It goes on answering with the last song after the music stopped,
 * so a song counts as playing only while its position moves. Times are a steady clock in ms.
 */
class SongWatch {
    var title = ""; private set
    var artist = ""; private set
    var posMs = 0; private set
    var durMs = 0; private set
    /** When the app last answered with a song (0: never). */
    var at = 0L; private set
    private var movedAt = 0L
    /** The position has moved at least once: this unit reports it, so it can be trusted to tell playing from paused. */
    var moves = false; private set
    private var holdUntil = 0L
    private var held = false

    fun answer(title: String, artist: String, pos: Int, dur: Int, now: Long) {
        if (title.isEmpty()) return
        val same = title == this.title && artist == this.artist
        if (at > 0 && (if (same) pos != posMs else true) && now >= holdUntil) {
            movedAt = now
            if (same) moves = true
        }
        this.title = title; this.artist = artist; posMs = maxOf(pos, 0); durMs = maxOf(dur, 0); at = now
    }

    /** A button was pressed, or the unit itself said play or pause: believed at once, while the phone catches up. */
    fun assume(on: Boolean, now: Long) {
        held = on
        holdUntil = now + 3500
        movedAt = if (on) now + 3500 else 0L
    }

    fun playing(now: Long): Boolean = if (now < holdUntil) held else movedAt > 0 && now - movedAt < 4000
    /** The app is answering these days (it is asked every 2 seconds). */
    fun fresh(now: Long): Boolean = at > 0 && now - at < 15_000
    /** The phone left. */
    fun clear() { title = ""; artist = ""; posMs = 0; durMs = 0; at = 0L; movedAt = 0L; holdUntil = 0L }
}

/** A finished call. type: in, out or miss. */
data class CallRecord(val number: String, val name: String, val type: String, val at: Long)

/** Turns the Bluetooth call events into a list of finished calls, for units whose Android call log stays empty. */
class CallWatch {
    companion object {
        const val INCOMING = 1
        const val DIALING = 2
        const val ACTIVE = 3
        const val ENDED = 4
    }

    private var type = ""
    private var number = ""
    private var name = ""
    private var at = 0L

    /** Returns the call when it ends, otherwise null. */
    fun onState(state: Int, number: String, name: String, now: Long): CallRecord? {
        if (number.isNotBlank()) this.number = number
        if (name.isNotBlank()) this.name = name
        when (state) {
            INCOMING -> if (type.isEmpty()) { type = "miss"; at = now }
            DIALING -> if (type.isEmpty()) { type = "out"; at = now }
            ACTIVE -> if (type != "out") { type = "in"; if (at == 0L) at = now }
            ENDED -> {
                val r = if (type.isNotEmpty() && this.number.isNotBlank()) CallRecord(this.number, this.name, type, at) else null
                type = ""; this.number = ""; this.name = ""; at = 0L
                return r
            }
        }
        return null
    }
}
