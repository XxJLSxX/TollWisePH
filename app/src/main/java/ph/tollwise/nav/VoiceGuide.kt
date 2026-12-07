package ph.tollwise.nav

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale

/**
 * Spoken turn-by-turn prompts through Android's text-to-speech, in English. The engine starts lazily on the first
 * [speak], and prompts queued before it is ready are spoken once it is.
 */
class VoiceGuide(private val context: Context) {
    private var tts: TextToSpeech? = null
    private var ready = false
    private val pending = mutableListOf<String>()
    var muted = false

    fun speak(text: String, interrupt: Boolean = false) {
        Log.i(TAG, "say: $text${if (muted) " (muted)" else ""}")
        if (muted) return
        val engine = tts ?: start()
        if (!ready) { pending += text; return }
        engine.speak(text, if (interrupt) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, text.hashCode().toString())
    }

    fun stop() {
        tts?.stop()
        pending.clear()
    }

    fun shutdown() {
        tts?.shutdown()
        tts = null
        ready = false
    }

    private fun start(): TextToSpeech {
        val engine = TextToSpeech(context.applicationContext) { status ->
            if (status != TextToSpeech.SUCCESS) {
                Log.w(TAG, "Text-to-speech unavailable ($status)")
                return@TextToSpeech
            }
            tts?.let { t ->
                // Philippine English if the engine has it, otherwise plain English.
                val ph = Locale.Builder().setLanguage("en").setRegion("PH").build()
                if (t.setLanguage(ph) < TextToSpeech.LANG_AVAILABLE) t.setLanguage(Locale.ENGLISH)
                t.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                ready = true
                pending.forEach { speak(it) }
                pending.clear()
            }
        }
        tts = engine
        return engine
    }

    private companion object {
        const val TAG = "VoiceGuide"
    }
}
