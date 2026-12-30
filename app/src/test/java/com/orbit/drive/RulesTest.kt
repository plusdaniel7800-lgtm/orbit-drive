package com.orbit.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    @Test
    fun barForAnyAppButOurSettings() {
        assertTrue(Rules.barAllowed(ownSettingsOpen = false, screenOn = true, finishing = false))
        assertFalse(Rules.barAllowed(ownSettingsOpen = true, screenOn = true, finishing = false))
        assertFalse(Rules.barAllowed(ownSettingsOpen = false, screenOn = false, finishing = false))
        assertFalse(Rules.barAllowed(ownSettingsOpen = false, screenOn = true, finishing = true))
    }

    @Test
    fun askAgainAtMostHourly() {
        assertTrue(Rules.mayAskAgain(nowMs = 10_000_000, lastAskMs = 0))
        assertFalse(Rules.mayAskAgain(nowMs = 10_000_000, lastAskMs = 9_000_000))
        assertTrue(Rules.mayAskAgain(nowMs = 10_000_000, lastAskMs = 10_000_000 - 3_600_000))
    }

    @Test
    fun musicSources() {
        assertTrue(Rules.isMusicSource("com.zjinnova.zlink"))
        assertTrue(Rules.isMusicSource("com.tw.bt"))
        assertTrue(Rules.isMusicSource("x.tlink.y"))
        assertTrue(Rules.isMusicSource("com.goodocom.gocsdk"))
        assertFalse(Rules.isMusicSource("com.android.settings"))
        assertFalse(Rules.isMusicSource("com.google.android.gms"))
    }

    @Test
    fun emptySessionsClearNow() {
        // the phone left: the player stops or loses its song, so the screen must clear
        assertFalse(Rules.keepSong(state = 1, title = "Song"))   // stopped
        assertFalse(Rules.keepSong(state = 0, title = "Song"))   // none
        assertFalse(Rules.keepSong(state = 7, title = "Song"))   // error
        assertFalse(Rules.keepSong(state = 3, title = "  "))     // playing, but no song name
        assertTrue(Rules.keepSong(state = 3, title = "Song"))    // playing
        assertTrue(Rules.keepSong(state = 2, title = "Song"))    // paused stays on screen
    }

    @Test
    fun pickTrackPriority() {
        val a = Track("A", "B", "app", "broadcast")
        assertEquals("A", Rules.pickTrack(listOf(null, Track("", "", "x", "notification"), a))?.title)
        assertEquals(null, Rules.pickTrack(listOf(null, null)))
        assertEquals("first", Rules.pickTrack(listOf(Track("first", "", "x", "broadcast"), a))?.title)
    }

    @Test
    fun parseVcf() {
        val text = "BEGIN:VCARD\r\nVERSION:2.1\r\nN:Cohen;Dan;;;\r\nFN:Dan Cohen\r\nTEL;TYPE=CELL:052-111\r\n 2233\r\nEND:VCARD\r\n" +
            "BEGIN:VCARD\nVERSION:2.1\nN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:;=D7=90=D7=9E=D7=90;;;\nTEL;CELL;PREF:+972501234567\nEND:VCARD\n" +
            "BEGIN:VCARD\nVERSION:3.0\nitem1.TEL;type=pref:03-5551234\nFN:Work\nEND:VCARD\n" +
            "BEGIN:VCARD\nFN:No number\nEND:VCARD\n"
        val out = Rules.parseVcf(text)
        assertEquals(listOf("Dan Cohen" to "052-1112233", "אמא" to "+972501234567", "Work" to "03-5551234"), out)
    }

    @Test
    fun mergeDedupe() {
        val out = Rules.mergeContacts(listOf(
            listOf("Mom" to "050-1234567"),
            listOf("אמא" to "+972501234567", "Dan" to "052-1")
        ))
        assertEquals(listOf("Mom" to "050-1234567", "Dan" to "052-1"), out)
        assertEquals(emptyList<Pair<String, String>>(), Rules.mergeContacts(listOf(listOf("" to "050"), listOf("x" to "no digits"))))
    }

    @Test
    fun greetOnlyOncePer5Min() {
        assertTrue(Rules.shouldGreet(1_000_000, 0))
        assertFalse(Rules.shouldGreet(1_000_000, 900_000))
        assertTrue(Rules.shouldGreet(1_300_000, 1_000_000))
        // the clock was set back (no GPS time yet): greet rather than stay silent for hours
        assertTrue(Rules.shouldGreet(1_000_000, 5_000_000))
    }

    @Test
    fun eqMapsTenBandsToTheUnit() {
        val page = listOf(0.0, 0.0, 0.0, 0.0, 0.0, 6.0, 0.0, 0.0, 0.0, 0.0)   // only 1 kHz up
        assertEquals(6.0, Rules.eqLevel(page, 1000.0, 0.0), 0.01)
        assertEquals(3.0, Rules.eqLevel(page, 707.1, 0.0), 0.05)              // half-way (in octaves) to 500 Hz
        assertEquals(0.0, Rules.eqLevel(page, 60.0, 0.0), 0.01)
        assertEquals(0.0, Rules.eqLevel(page, 20.0, 0.0), 0.01)               // below the first band: same as it
        val flat = List(10) { 0.0 }
        assertEquals(4.0, Rules.eqLevel(flat, 14000.0, 4.0), 0.01)            // treble lifts the top
        assertEquals(0.0, Rules.eqLevel(flat, 230.0, 4.0), 0.01)              // and not the bass
        assertEquals(12.0, Rules.eqLevel(List(10) { 20.0 }, 1000.0, 0.0), 0.01) // never past ±12 dB
    }

    @Test
    fun carplayMatch() {
        assertTrue("tlink" in Rules.CARPLAY)
        assertTrue(Rules.isCarplay("com.zjinnova.zlink"))
        assertTrue(Rules.isCarplay("com.tlink.carplay"))
        assertFalse(Rules.isCarplay("com.waze"))
    }

    @Test
    fun weatherJson() {
        val api = """{"current":{"temperature_2m":23.4,"weather_code":2},"daily":{"temperature_2m_max":[24.1,25.0,19.2],"weather_code":[2,3,61]}}"""
        assertEquals("""{"t":23.4,"code":2,"tomorrow":[25.0,3],"next":[19.2,61]}""", Rules.weatherFor(api))
        assertEquals(null, Rules.weatherFor("""{"error":true}"""))
        assertEquals(null, Rules.weatherFor("not json"))
    }

    @Test
    fun barFitsTheRealScreen() {
        // the unit reports 1920 to the bar while the screen is 1280 wide: the width Orbit itself measured wins
        assertEquals(1280, Rules.screenWidth(savedPx = 1280, reportedPx = 1920))
        assertEquals(1920, Rules.screenWidth(savedPx = 0, reportedPx = 1920))
        assertEquals(listOf(1280, 84), Rules.barBox(1280, 100, false).toList())
        assertEquals(listOf(420, 100), Rules.barBox(1280, 100, true).toList())
        assertEquals(listOf(1280, 67), Rules.barBox(1280, 80, false).toList())
        assertEquals(listOf(1280, 50), Rules.barBox(1280, 5, false).toList())   // never smaller than 60%
        assertEquals(listOf(1024, 67), Rules.barBox(1024, 100, false).toList())
    }

    @Test
    fun barClearsTheUnitsOwnStrip() {
        assertEquals(52, Rules.barLift(1280, userPx = null, topway = true, liftedByAndroid = false))
        assertEquals(0, Rules.barLift(1280, userPx = null, topway = true, liftedByAndroid = true))
        assertEquals(0, Rules.barLift(1280, userPx = null, topway = false, liftedByAndroid = false))
        assertEquals(30, Rules.barLift(1280, userPx = 30, topway = true, liftedByAndroid = true))
        assertEquals(0, Rules.barLift(1280, userPx = 0, topway = true, liftedByAndroid = false))
        assertEquals(78, Rules.barLift(1920, userPx = null, topway = true, liftedByAndroid = false))
    }

    @Test
    fun songNamesAsTopwaySendsThem() {
        assertEquals("Song" to "Singer", Rules.songFrom(mapOf("musicTitle" to " Song ", "musicaArtist" to "Singer")))
        assertEquals("Song" to "Singer", Rules.songFrom(mapOf("trackTitle" to "Song", "artist" to "Singer")))
        assertEquals("Song" to "", Rules.songFrom(mapOf("TITLE" to "Song")))
        assertEquals("a" to "", Rules.songFrom(mapOf("musicTitle" to "", "musicPath" to "/mnt/usb/a.mp3")))
        assertEquals(null, Rules.songFrom(mapOf("artist" to "Singer", "musicTitle" to " ")))
    }

    @Test
    fun onlyTheMakersPhoneBooks() {
        assertTrue(Rules.isPhoneBook("com.tw.bt", "com.tw.bt.phonebook"))
        assertTrue(Rules.isPhoneBook("com.tw.bt", "com.tw.bt.provider"))
        assertTrue(Rules.isPhoneBook("com.goodocom.gocsdk", "com.goodocom.contacts"))
        assertFalse(Rules.isPhoneBook("com.facebook.katana", "com.facebook.katana.provider.call"))
        assertFalse(Rules.isPhoneBook("com.whatsapp", "com.whatsapp.provider.contact"))
        assertFalse(Rules.isPhoneBook("com.tw.notebooks", "com.tw.notebooks.files"))
    }

    @Test
    fun topwayCodesOnlyWhenKnown() {
        assertEquals(19, Rules.xtCode("btCall", mapOf("btCall" to 19), "v9"))
        assertEquals(21, Rules.xtCode("btCall", mapOf("btCall" to 21), "v2022.02.17"))     // the service's own table wins
        assertEquals(19, Rules.xtCode("btCall", emptyMap(), "v2022.02.17"))
        assertEquals(null, Rules.xtCode("btCall", emptyMap(), "v2024.01.01"))              // unknown version: never guess
        assertEquals(null, Rules.xtCode("btCall", mapOf("other" to 1), "v2022.02.17"))     // table without it: not on this unit
        assertEquals(null, Rules.xtCode("killProject", mapOf("killProject" to 50), "v2022.02.17"))
    }

    @Test
    fun callPartyInAnyOrder() {
        assertEquals("0521112233" to "Dan", Rules.callParty("Dan", "0521112233"))
        assertEquals("+972521112233" to "", Rules.callParty("+972521112233", null))
        assertEquals("052-1112233" to "Dan", Rules.callParty("052-1112233", "Dan"))
        assertEquals("" to "Dan", Rules.callParty("", "Dan"))
    }

    @Test
    fun callsBecomeRecents() {
        val w = CallWatch()
        // answered incoming
        assertEquals(null, w.onState(CallWatch.INCOMING, "0521112233", "", 1000))
        assertEquals(null, w.onState(CallWatch.ACTIVE, "0521112233", "", 2000))
        assertEquals(CallRecord("0521112233", "", "in", 1000), w.onState(CallWatch.ENDED, "0521112233", "", 9000))
        // missed
        w.onState(CallWatch.INCOMING, "0530000000", "", 10000)
        assertEquals("miss", w.onState(CallWatch.ENDED, "", "", 12000)?.type)
        // dialled, number arrives late
        w.onState(CallWatch.DIALING, "", "", 20000)
        w.onState(CallWatch.ACTIVE, "0540000000", "Noa", 21000)
        assertEquals(CallRecord("0540000000", "Noa", "out", 20000), w.onState(CallWatch.ENDED, "", "", 30000))
        // nothing going on, or no number: no record
        assertEquals(null, w.onState(CallWatch.ENDED, "", "", 31000))
        w.onState(CallWatch.INCOMING, "", "", 40000)
        assertEquals(null, w.onState(CallWatch.ENDED, "", "", 41000))
    }

    @Test
    fun contactsFromThePhoneOverWifi() {
        val got = ArrayList<String>()
        val s = ShareServer("123456", { "<p>contacts</p>" }) { got += it; 2 }
        val port = s.start(0)
        fun send(path: String, body: String? = null): Pair<Int, String> {
            val u = java.net.URL("http://127.0.0.1:$port$path").openConnection() as java.net.HttpURLConnection
            if (body != null) { u.requestMethod = "POST"; u.doOutput = true; u.outputStream.use { it.write(body.toByteArray()) } }
            val code = u.responseCode
            return code to ((if (code < 400) u.inputStream else u.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "")
        }
        try {
            assertEquals(200, send("/").first)
            assertEquals(404, send("/etc/passwd").first)
            assertEquals(403, send("/up?code=000000", "BEGIN:VCARD").first)
            assertEquals(0, got.size)
            assertEquals(200 to "2", send("/up?code=123456", "BEGIN:VCARD דני"))
            assertEquals(listOf("BEGIN:VCARD דני"), got)
            // guessing the code: closed after 10 wrong tries, even for the right code
            for (i in 1..10) send("/up?code=00000$i".take(16), "x")
            assertEquals(403, send("/up?code=123456", "BEGIN:VCARD").first)
        } finally { s.stop() }
    }

    @Test
    fun shareServerSurvivesRubbish() {
        val s = ShareServer("123456", { "" }) { 1 }
        val port = s.start(0)
        try {
            java.net.Socket("127.0.0.1", port).use { it.getOutputStream().write("\r\n\r\n".toByteArray()) }
            java.net.Socket("127.0.0.1", port).use { it.getOutputStream().write("POST /up?code=123456 HTTP/1.1\r\nContent-Length: 99999999999\r\n\r\n".toByteArray()); assertTrue(it.getInputStream().readBytes().toString(Charsets.UTF_8).contains("413")) }
            java.net.Socket("127.0.0.1", port).use { it.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray()); assertTrue(it.getInputStream().readBytes().toString(Charsets.UTF_8).contains("200")) }
        } finally { s.stop() }
    }

    @Test
    fun barComesBackByItself() {
        // another app is in front: the bar is up, whatever made it disappear
        assertTrue(Rules.barShouldShow(orbitInFront = false, settingsAgeMs = -1, screenOn = true, reversing = false))
        assertFalse(Rules.barShouldShow(orbitInFront = true, settingsAgeMs = -1, screenOn = true, reversing = false))
        assertFalse(Rules.barShouldShow(orbitInFront = false, settingsAgeMs = -1, screenOn = false, reversing = false))
        assertFalse(Rules.barShouldShow(orbitInFront = false, settingsAgeMs = -1, screenOn = true, reversing = true))
        // a settings screen Orbit opened: away at first, but not for ever
        assertFalse(Rules.barShouldShow(orbitInFront = false, settingsAgeMs = 5_000, screenOn = true, reversing = false))
        assertTrue(Rules.barShouldShow(orbitInFront = false, settingsAgeMs = 90_000, screenOn = true, reversing = false))
    }

    @Test
    fun reverseNeverSticks() {
        assertFalse(Rules.reversing(0L, 1_000_000L))
        assertTrue(Rules.reversing(1_000_000L, 1_060_000L))
        assertFalse(Rules.reversing(1_000_000L, 1_000_000L + 5 * 60_000L))
        assertFalse(Rules.reversing(2_000_000L, 1_000_000L))          // the clock jumped back
        assertEquals(52, Rules.xtCode("getReverseStatus", emptyMap(), "2022.02.17"))
    }

    @Test
    fun onlyRealPlayersCountAsMusic() {
        for (p in listOf("com.dofun.dofunweather.main", "com.tw.driveperk", "com.dofun.carassistant.car", "com.tw.carinfoservice")) assertFalse(p, Rules.isMusicSource(p))
        for (p in listOf("com.tw.music", "com.tw.bt", "com.spotify.music", "com.dofun.btmusic")) assertTrue(p, Rules.isMusicSource(p))
    }

    @Test
    fun iphoneHotspot() {
        fun ip(a: Int, b: Int, c: Int, d: Int) = a or (b shl 8) or (c shl 16) or (d shl 24)
        assertTrue(Rules.isIphoneHotspot(ip(172, 20, 10, 1)))
        assertFalse(Rules.isIphoneHotspot(ip(192, 168, 1, 1)))
        assertFalse(Rules.isIphoneHotspot(0))
    }

    @Test
    fun carplayStateFromZlink() {
        assertEquals("CONNECTING", Rules.linkState("", "CONNECTING", "carplay_wireless"))
        assertEquals("CONNECTED", Rules.linkState("CONNECTING", "CONNECTED", "carplay_wireless"))
        assertEquals("CONNECTED", Rules.linkState("CONNECTED", "MAIN_PAGE_HIDDEN", null))
        assertEquals("CONNECTED", Rules.linkState("CONNECTED", "PHONE_CALL_ON", "carplay_wireless"))
        assertEquals("OFF", Rules.linkState("CONNECTED", "DISCONNECT", "carplay_wireless"))
        assertEquals("", Rules.linkState("", "MAIN_PAGE_SHOW", null))
    }

    @Test
    fun songActionsFromTheMakersApps() {
        // strings inside an app are stored as: length byte, text, zero. The length can look like a letter or a digit.
        fun s(v: String) = byteArrayOf(v.length.toByte()) + v.toByteArray() + byteArrayOf(0)
        val dex = s("com.tw.btmusic.info") + s("com.tw.bt.service.action.current.track.changed.x") + s("com.tw.reverse.on") +
            s("com.android.getelementattrrsp") + s("hello music info") + s("com.facebook.music.info")
        assertEquals(setOf("com.tw.btmusic.info", "com.tw.bt.service.action.current.track.changed.x", "com.android.getelementattrrsp"), Rules.musicActions(dex))
    }

    @Test
    fun newDriveAfterBootOrSleep() {
        assertTrue(Rules.newDrive(8, 7, 0L, 0L))                       // a real boot
        assertTrue(Rules.newDrive(7, 7, 900_000L, 100_000L))           // slept while the car was parked
        assertTrue(Rules.newDrive(-1, -1, 0L, 900_000L))               // booted, on a unit that does not count boots
        assertFalse(Rules.newDrive(7, 7, 100_000L, 100_000L))          // still the same drive
        assertFalse(Rules.newDrive(7, 7, 130_000L, 100_000L))          // a short stop
        assertFalse(Rules.newDrive(7, 7, 99_999L, 100_000L))           // the two clocks are read a moment apart
    }

    @Test
    fun extendedActionNumber() {
        assertEquals(67, Rules.xtExtended(emptyMap(), "2022.02.17"))
        assertEquals(70, Rules.xtExtended(mapOf("extendedInterface" to 70), "2022.02.17"))
        assertEquals(null, Rules.xtExtended(emptyMap(), "2025.01.01"))
    }

    @Test
    fun songFromTheBluetoothApp() {
        assertEquals("", Rules.cleanSong("Not Provided"))
        assertEquals("", Rules.cleanSong(null))
        assertEquals("שיר", Rules.cleanSong(" שיר "))
        val s = SongWatch()
        assertFalse(s.fresh(1000L))
        s.answer("A", "x", 5000, 200_000, 10_000L)
        assertTrue(s.fresh(11_000L)); assertFalse(s.playing(11_000L))  // one answer says nothing yet: it may be the last song of yesterday
        s.answer("A", "x", 7000, 200_000, 12_000L)
        assertTrue(s.playing(12_500L)); assertTrue(s.moves)
        s.answer("A", "x", 7000, 200_000, 14_000L)
        s.answer("A", "x", 7000, 200_000, 16_000L)
        assertFalse(s.playing(16_100L))                                // the position stands still: paused
        s.answer("B", "", 0, 100_000, 18_000L)
        assertTrue(s.playing(18_100L)); assertEquals("B", s.title)
        s.answer("", "", 0, 0, 19_000L)
        assertEquals("B", s.title)                                     // an empty answer between songs is ignored
        s.assume(false, 20_000L)
        s.answer("B", "", 2500, 100_000, 21_000L)
        assertFalse(s.playing(21_100L))                                // a late position right after "pause" does not flip it back
        assertFalse(s.playing(24_000L))
        s.assume(true, 30_000L)
        assertTrue(s.playing(31_000L))
        assertFalse(s.playing(40_000L))                                // it never really started
        s.clear()
        assertFalse(s.fresh(41_000L)); assertEquals("", s.title)
    }

    @Test fun returningHomeIsNotAnEndlessFight() {
        assertEquals(true, Rules.mayReturn(emptyList(), 0))
        assertEquals(true, Rules.mayReturn(listOf(0L, 5_000L), 9_000))
        assertEquals(false, Rules.mayReturn(listOf(0L, 5_000L, 9_000L), 12_000))
        assertEquals(true, Rules.mayReturn(listOf(0L, 5_000L, 9_000L), 9_000 + 601_000))
        assertEquals(true, Rules.mayReturn(listOf(0L, 50_000L, 90_000L), 95_000))
    }

    @Test fun smallNavigationWindow() {
        fun s(on: Boolean = true, app: Boolean = true, feature: Boolean = false, secure: Boolean = true, allowed: Boolean = true, set: Int = 4, boot: Int = 5, fails: Int = 0, worked: Boolean = false, failedAt: Int = -1) =
            Rules.navWindow(on, app, feature, secure, allowed, set, boot, fails, worked, failedAt)
        assertEquals("off", s(on = false))
        assertEquals("none", s(app = false))
        assertEquals("perm", s(secure = false, allowed = false))
        assertEquals("restart", s(set = 5))                 // switched on in this start of the unit: counts from the next
        assertEquals("ready", s())
        assertEquals("ready", s(set = -1))                  // it was already on, not by Orbit
        assertEquals("ready", s(feature = true, secure = false, allowed = false))
        assertEquals("restart", s(fails = 1, failedAt = 5)) // the app may still have been open full screen: once more after a restart
        assertEquals("ready", s(fails = 1, failedAt = 4))
        assertEquals("failed", s(fails = 2, failedAt = 4))
        assertEquals("ready", s(fails = 2, worked = true))  // it worked before: one bad moment does not end it
        assertEquals("failed", s(fails = 3, worked = true))
    }

    @Test fun whichWindowIsTried() {
        // Topway's own navigation window comes first: it needs no approval and no restart
        assertEquals("tw", Rules.navWay("ready", 0, false))
        assertEquals("tw", Rules.navWay("perm", 0, false))
        assertEquals("tw", Rules.navWay("restart", 0, false))
        // it opened full screen: Android's own window, when that is allowed
        assertEquals("own", Rules.navWay("ready", 1, false))
        assertEquals("", Rules.navWay("restart", 1, false))
        assertEquals("", Rules.navWay("perm", 1, false))
        assertEquals("", Rules.navWay("failed", 1, false))
        // it worked once: one bad moment does not end it, three in a row do
        assertEquals("tw", Rules.navWay("ready", 2, true))
        assertEquals("own", Rules.navWay("ready", 3, true))
        // switched off, or no navigation app
        assertEquals("", Rules.navWay("off", 0, true))
        assertEquals("", Rules.navWay("none", 0, false))
    }

    @Test fun halfAScreen() {
        fun s(installed: Boolean = true, direct: Boolean = false, service: Boolean = true, fails: Int = 0, worked: Boolean = false) = Rules.halfState(installed, direct, service, fails, worked)
        assertEquals("ready", s())
        assertEquals("access", s(service = false))
        assertEquals("ready", s(direct = true, service = false))      // newer Android needs no approval
        assertEquals("none", s(installed = false))
        assertEquals("ready", s(fails = 1))                           // one more try
        assertEquals("failed", s(fails = 2))
        assertEquals("ready", s(fails = 2, worked = true))            // it worked before: one bad moment does not end it
        assertEquals("failed", s(fails = 3, worked = true))
    }

    @Test fun coverSearch() {
        assertEquals(listOf("Too Good (feat. Rihanna) Drake", "Too Good Drake"), Rules.coverQueries("Too Good (feat. Rihanna)", "Drake"))
        assertEquals(listOf("Yellow - Remastered 2011 Coldplay", "Yellow Coldplay"), Rules.coverQueries("Yellow - Remastered 2011", "Coldplay"))
        assertEquals(listOf("Song A & B", "Song A"), Rules.coverQueries("Song", "A & B"))
        assertEquals(listOf("שיר"), Rules.coverQueries("שיר", ""))
        assertEquals(emptyList<String>(), Rules.coverQueries(" ", ""))
        val found = listOf("Too Good" to "Tribute Band", "One Dance" to "Drake", "Too Good (feat. Rihanna)" to "Drake")
        assertEquals(2, Rules.pickCover(found, "Too Good", "Drake"))
        assertEquals(1, Rules.pickCover(found.take(2), "Too Good", "Drake"))
        assertEquals(0, Rules.pickCover(found, "Too Good", ""))
        assertEquals(-1, Rules.pickCover(found, "Other", "Nobody"))     // no picture rather than a wrong one
        assertEquals(-1, Rules.pickCover(emptyList(), "Other", "Nobody"))
        assertEquals(10_000L, Rules.coverWait(0))
        assertEquals(120_000L, Rules.coverWait(9))
    }

    @Test fun theApprovalList() {
        val long = "com.orbit.drive/com.orbit.drive.SplitService"
        val short = "com.orbit.drive/.SplitService"
        assertEquals(long, Rules.withService("", long))
        assertEquals(long, Rules.withService("null", long))
        assertEquals("a.b/a.b.C:$long", Rules.withService("a.b/a.b.C", long))        // what others switched on stays
        assertEquals("a.b/a.b.C:$long", Rules.withService("a.b/a.b.C:$long", long))  // and nothing is listed twice
        assertEquals(true, Rules.hasService("a.b/a.b.C:$long", long, short))
        assertEquals(true, Rules.hasService(short, long, short))
        assertEquals(false, Rules.hasService("a.b/a.b.C", long, short))
        assertEquals(false, Rules.hasService("", long, short))
    }

    @Test fun whereTheUnitPutsItsWindow() {
        assertEquals(listOf(.25, .1, .5, .5), Rules.navRect(listOf("320", "72", "640", "360"), 1280, 720))
        assertEquals(null, Rules.navRect(listOf("", "", "", ""), 1280, 720))        // the unit does not say
        assertEquals(null, Rules.navRect(listOf("0", "0", "0", "0"), 1280, 720))
        assertEquals(null, Rules.navRect(listOf("820", "77", "1017", "376"), 1280, 720)) // made for another screen
        assertEquals(null, Rules.navRect(listOf("0", "0", "1280", "720"), 1280, 720))    // that is no small window
    }
}