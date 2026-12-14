package com.orbit.drive

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** The greeting voice: English, a calm British male voice when the unit has one. */
object Speech : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    var voiceName: String = ""
        private set

    fun init(ctx: Context) {
        if (tts == null) tts = TextToSpeech(ctx.applicationContext, this)
    }

    override fun onInit(status: Int) {
        val t = tts ?: return
        if (status != TextToSpeech.SUCCESS) return
        t.language = Locale.UK
        val voices = try { t.voices } catch (e: Exception) { null }
        val gb = voices.orEmpty().filter { it.locale.language == "en" && it.locale.country == "GB" && !it.isNetworkConnectionRequired }
        val male = gb.firstOrNull { v ->
            val n = v.name.lowercase()
            !n.contains("female") && (n.contains("rjs") || n.contains("gbd") || n.contains("male"))
        }
        (male ?: gb.firstOrNull())?.let {
            t.voice = it
            voiceName = it.name
        }
        t.setPitch(0.9f)
        t.setSpeechRate(0.92f)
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
}
