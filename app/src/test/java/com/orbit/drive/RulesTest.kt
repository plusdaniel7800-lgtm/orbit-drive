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
}
