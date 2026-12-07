package app.yadro.assistant

import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CoreState { IDLE, LISTENING, THINKING, WORKING, ERROR }

data class Reply(val id: Long, val text: String, val error: Boolean)

/** Общее состояние для экрана: что показывает ядро, строка статуса, последний ответ и журнал. */
object Bus {
    val state = MutableStateFlow(CoreState.IDLE)
    val status = MutableStateFlow("")
    val reply = MutableStateFlow<Reply?>(null)

    private val lines = ArrayList<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun say(text: String, error: Boolean = false) {
        reply.value = Reply(System.currentTimeMillis(), text, error)
    }

    fun log(s: String) {
        synchronized(lines) {
            lines.add(fmt.format(Date()) + " " + s.replace('\n', ' ').take(400))
            while (lines.size > 250) lines.removeAt(0)
        }
    }

    fun logText(): String = synchronized(lines) { lines.joinToString("\n") }

    fun clearLog() {
        synchronized(lines) { lines.clear() }
    }
}
