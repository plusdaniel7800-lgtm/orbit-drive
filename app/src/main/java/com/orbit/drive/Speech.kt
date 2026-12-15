package com.orbit.drive

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/** The greeting voice: English, a warm and friendly female voice when the unit has one. */
object Speech : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    var voiceName: String = ""
        private set

    /** Google's offline female English voices, the warmest first. Names like en-gb-x-gba-local. */
    private val FEMALE = listOf("en-gb-x-gba", "en-us-x-sfg", "en-us-x-tpf", "en-gb-x-gbc", "en-gb-x-gbg", "en-us-x-iob", "en-us-x-iog", "en-au-x-afa", "en-au-x-aua")
    private val MALE = listOf("rjs", "gbb", "gbd", "iom", "iol", "tpd", "tpc", "auc", "aud", "male")

    fun init(ctx: Context) {
        if (tts != null) return
        // these units often default to a Chinese speech engine; Google's has the nice English voices
        val google = "com.google.android.tts"
        val hasGoogle = try { ctx.packageManager.getPackageInfo(google, 0); true } catch (e: Exception) { false }
        tts = if (hasGoogle) TextToSpeech(ctx.applicationContext, this, google) else TextToSpeech(ctx.applicationContext, this)
    }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        t.language = Locale.UK
        val voices: List<Voice> = try { t.voices?.toList() } catch (e: Exception) { null }.orEmpty()
            .filter { it.locale.language == "en" && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in (it.features ?: emptySet()) }
            .sortedBy { if (it.isNetworkConnectionRequired) 1 else 0 }
        fun isMale(v: Voice): Boolean { val n = v.name.lowercase().replace("female", ""); return MALE.any { n.contains(it) } }
        val pick = FEMALE.firstNotNullOfOrNull { code -> voices.firstOrNull { it.name.lowercase().startsWith(code) && !it.isNetworkConnectionRequired } }
            ?: voices.firstOrNull { it.name.lowercase().contains("female") }
            ?: voices.firstOrNull { it.locale.country == "GB" && !isMale(it) }
            ?: voices.firstOrNull { !isMale(it) }
        pick?.let {
            t.voice = it
            voiceName = it.name
        }
        t.setAudioAttributes(
            android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        t.setPitch(1.03f)
        t.setSpeechRate(0.95f)
        ready = true
        pending?.let { t.speak(it, TextToSpeech.QUEUE_FLUSH, null, "orbit") }
        pending = null
    }

    fun say(ctx: Context, text: String) {
        init(ctx)
        if (!ready) {
            pending = text
            return
        }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "orbit")
    }

    fun ready() = ready

    /** The chosen voice is one of the known female voices (or says so in its name). */
    fun isFemale(): Boolean {
        val n = voiceName.lowercase()
        return n.isNotEmpty() && (FEMALE.any { n.startsWith(it) } || n.contains("female"))
    }
}
