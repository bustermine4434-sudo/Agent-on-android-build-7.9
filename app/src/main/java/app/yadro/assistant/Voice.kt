package app.yadro.assistant

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Озвучивание ответов синтезатором речи телефона. */
object Voice : TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    @Volatile
    private var ready = false

    fun init(ctx: Context) {
        try {
            tts = TextToSpeech(ctx.applicationContext, this)
        } catch (e: Exception) {
            Bus.log("Синтезатор речи недоступен: ${e.message}")
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            try {
                tts?.setLanguage(Locale("ru", "RU"))
            } catch (e: Exception) {
            }
            ready = true
        }
    }

    fun speak(text: String) {
        if (!ready || !Store.bool("tts", true)) return
        try {
            tts?.speak(text.take(700), TextToSpeech.QUEUE_FLUSH, null, "yadro")
        } catch (e: Exception) {
        }
    }

    fun stop() {
        try {
            tts?.stop()
        } catch (e: Exception) {
        }
    }
}
