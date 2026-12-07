package app.yadro.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Управление ассистентом через своего Telegram-бота: пишете боту задачу, получаете итог.
 * Бот слушается только того, кто отправил ему код привязки из настроек приложения.
 */
object TelegramBot {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    private val http: OkHttpClient by lazy {
        Llm.http.newBuilder().readTimeout(50, TimeUnit.SECONDS).build()
    }

    private var job: Job? = null
    private var runningToken = ""
    private var badPairs = 0

    fun bound(): Boolean = Store.str("tg_token").isNotBlank() && Store.str("tg_chat").isNotBlank()

    @Synchronized
    fun start() {
        val token = Store.str("tg_token").trim()
        if (token == runningToken && job?.isActive == true) return
        job?.cancel()
        job = null
        runningToken = token
        if (token.isEmpty()) return
        job = scope.launch { poll(token) }
    }

    private suspend fun api(token: String, method: String, body: JSONObject): JSONObject {
        val req = Request.Builder()
            .url("https://api.telegram.org/bot$token/$method")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        val resp = http.newCall(req).await()
        val text = withContext(Dispatchers.IO) { resp.use { r -> r.body?.string() ?: "" } }
        return JSONObject(text)
    }

    private suspend fun sendTo(token: String, chat: String, text: String) {
        api(token, "sendMessage", JSONObject().put("chat_id", chat).put("text", text.take(4000)))
    }

    fun send(text: String) {
        val token = Store.str("tg_token").trim()
        val chat = Store.str("tg_chat")
        if (token.isEmpty() || chat.isEmpty()) return
        scope.launch {
            try {
                sendTo(token, chat, text)
            } catch (e: Exception) {
                Bus.log("Telegram: сообщение не отправлено (${e.message})")
            }
        }
    }

    fun sendConfirm(id: Int, question: String) {
        val token = Store.str("tg_token").trim()
        val chat = Store.str("tg_chat")
        if (token.isEmpty() || chat.isEmpty()) return
        scope.launch {
            try {
                val row = JSONArray()
                    .put(JSONObject().put("text", "Да").put("callback_data", "c:$id:y"))
                    .put(JSONObject().put("text", "Нет").put("callback_data", "c:$id:n"))
                val markup = JSONObject().put("inline_keyboard", JSONArray().put(row))
                api(
                    token, "sendMessage",
                    JSONObject().put("chat_id", chat).put("text", "Нужно подтверждение:\n${question.take(3500)}").put("reply_markup", markup)
                )
            } catch (e: Exception) {
                Bus.log("Telegram: вопрос не отправлен (${e.message})")
            }
        }
    }

    private suspend fun poll(token: String) {
        var offset = 0L
        Bus.log("Telegram: слушаю бота")
        while (currentCoroutineContext().isActive) {
            try {
                val r = api(
                    token, "getUpdates",
                    JSONObject().put("timeout", 30).put("offset", offset)
                        .put("allowed_updates", JSONArray().put("message").put("callback_query"))
                )
                if (!r.optBoolean("ok")) {
                    Bus.log("Telegram: ${r.optString("description")}")
                    delay(if (r.optInt("error_code") == 401) 60_000L else 5_000L)
                } else {
                    val arr = r.optJSONArray("result")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val u = arr.getJSONObject(i)
                            offset = u.optLong("update_id") + 1
                            try {
                                handle(token, u)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Bus.log("Telegram: ошибка обработки (${e.message})")
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                delay(5_000L)
            }
        }
    }

    private suspend fun handle(token: String, u: JSONObject) {
        val owner = Store.str("tg_chat")
        val cb = u.optJSONObject("callback_query")
        if (cb != null) {
            val chatObj = cb.optJSONObject("message")?.optJSONObject("chat")
            val chat = if (chatObj != null) chatObj.optLong("id").toString() else ""
            if (owner.isNotEmpty() && chat == owner) {
                val parts = cb.optString("data").split(':')
                if (parts.size == 3 && parts[0] == "c") {
                    Confirm.resolve(parts[1].toIntOrNull() ?: -1, if (parts[2] == "y") "yes" else "no")
                }
            }
            api(token, "answerCallbackQuery", JSONObject().put("callback_query_id", cb.optString("id")))
            return
        }
        val msg = u.optJSONObject("message") ?: return
        val chatObj = msg.optJSONObject("chat") ?: return
        if (chatObj.optString("type") != "private") return
        val chat = chatObj.optLong("id").toString()
        val text = msg.optString("text").trim()

        if (owner.isEmpty()) {
            if (badPairs > 20) return
            if (text == Store.pairCode()) {
                Store.set("tg_chat", chat)
                Store.set("tg_code", "")
                badPairs = 0
                sendTo(token, chat, "Готово, бот привязан к вам. Пишите задачу обычным сообщением. /stop останавливает работу.")
            } else {
                badPairs++
                sendTo(token, chat, "Бот ещё не привязан. Отправьте 6-значный код из настроек приложения «Ядро».")
            }
            return
        }
        if (chat != owner) return
        if (text.isEmpty()) {
            sendTo(token, chat, "Пока понимаю только текстовые сообщения.")
            return
        }
        when {
            text == "/start" || text == "/help" ->
                sendTo(token, chat, "Напишите задачу, и телефон её выполнит. «@Имя задача» отправит её конкретному агенту. /stop останавливает работу.")
            text == "/stop" -> {
                TaskManager.stopAll("Остановлено.")
                sendTo(token, chat, "Остановлено.")
            }
            Confirm.answerText(text) -> {
            }
            else -> {
                TaskManager.submit(text, Source.TELEGRAM)
                sendTo(token, chat, "Принято, работаю.")
            }
        }
    }
}
