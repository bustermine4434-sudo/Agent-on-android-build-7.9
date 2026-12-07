package app.yadro.assistant

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class LlmException(message: String, val rateLimited: Boolean = false) : Exception(message)

data class Msg(val role: String, var content: String)

/** Ожидание ответа сервера с поддержкой отмены: при остановке задачи запрос обрывается сразу. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation {
        try {
            cancel()
        } catch (e: Throwable) {
        }
    }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}

object Llm {
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Клиент только для серверов GigaChat, если пользователь сам включил «не проверять сертификат». */
    private val sberInsecure: OkHttpClient by lazy {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf(tm), SecureRandom())
        http.newBuilder()
            .sslSocketFactory(ssl.socketFactory, tm)
            .hostnameVerifier { host, _ -> host.endsWith("sberbank.ru") }
            .build()
    }

    private var gigaToken = ""
    private var gigaExpires = 0L
    private var gigaForKey = ""

    private fun client(id: String): OkHttpClient =
        if (id == "gigachat" && Store.bool("giga_insecure")) sberInsecure else http

    fun base(id: String): String {
        var b = if (id == "custom") Store.str("base_custom") else Store.def(id).baseUrl
        b = b.trim().trimEnd('/')
        if (b.endsWith("/chat/completions")) b = b.removeSuffix("/chat/completions")
        return b
    }

    private suspend fun exec(client: OkHttpClient, req: Request): Pair<Int, String> {
        val resp = client.newCall(req).await()
        return withContext(Dispatchers.IO) {
            resp.use { r -> Pair(r.code, r.body?.string() ?: "") }
        }
    }

    private fun errText(body: String): String {
        try {
            val j = JSONObject(body)
            val e = j.optJSONObject("error")
            if (e != null) {
                val m = e.optString("message")
                if (m.isNotBlank()) return m.take(300)
            }
            val m2 = j.optString("message")
            if (m2.isNotBlank()) return m2.take(300)
            val e2 = j.optString("error")
            if (e2.isNotBlank()) return e2.take(300)
        } catch (e: Exception) {
        }
        return body.take(300)
    }

    private suspend fun gigaAccess(): String {
        val key = Store.key("gigachat").removePrefix("Basic ").trim()
        if (key.isEmpty()) throw LlmException("не задан ключ")
        if (gigaToken.isNotEmpty() && gigaForKey == key && System.currentTimeMillis() < gigaExpires - 60_000) return gigaToken
        val scope = Store.str("giga_scope").trim().ifBlank { "GIGACHAT_API_PERS" }
        val req = Request.Builder()
            .url("https://ngw.devices.sberbank.ru:9443/api/v2/oauth")
            .header("Authorization", "Basic $key")
            .header("RqUID", UUID.randomUUID().toString())
            .header("Accept", "application/json")
            .post(FormBody.Builder().add("scope", scope).build())
            .build()
        val (code, text) = exec(client("gigachat"), req)
        if (code !in 200..299) throw LlmException("авторизация GigaChat не прошла (HTTP $code): ${errText(text)}")
        val j = JSONObject(text)
        gigaToken = j.optString("access_token")
        gigaExpires = j.optLong("expires_at", System.currentTimeMillis() + 25 * 60_000)
        gigaForKey = key
        if (gigaToken.isEmpty()) throw LlmException("GigaChat не выдал токен")
        return gigaToken
    }

    private suspend fun bearer(id: String): String =
        if (id == "gigachat") gigaAccess() else Store.key(id)

    private fun explain(id: String, e: Exception): String {
        if (e is SSLException && id == "gigachat") {
            return "телефон не доверяет сертификату Сбера. Включите в настройках GigaChat галочку «Не проверять сертификат» или установите корневой сертификат Минцифры"
        }
        if (e is IOException) return "нет связи с сервером (${e.message ?: e.javaClass.simpleName})"
        return e.message ?: e.javaClass.simpleName
    }

    /** Один запрос к конкретной нейросети. Все поставщики работают по формату chat/completions. */
    suspend fun chatWith(id: String, messages: List<Msg>): String {
        try {
            val base = base(id)
            if (base.isEmpty()) throw LlmException("не задан адрес API")
            val arr = JSONArray()
            for (m in messages) arr.put(JSONObject().put("role", m.role).put("content", m.content))
            val body = JSONObject().put("model", Store.model(id)).put("temperature", 0.2).put("messages", arr)
            val rb = Request.Builder().url("$base/chat/completions").post(body.toString().toRequestBody(JSON_TYPE))
            val token = bearer(id)
            if (token.isNotEmpty()) rb.header("Authorization", "Bearer $token")
            if (id == "openrouter") rb.header("X-Title", "Yadro")
            val (code, text) = exec(client(id), rb.build())
            if (code == 429) throw LlmException("лимит запросов исчерпан (HTTP 429)", true)
            if (code == 401 || code == 403) throw LlmException("ключ не принят (HTTP $code): ${errText(text)}")
            if (code !in 200..299) throw LlmException("HTTP $code: ${errText(text)}")
            val j = JSONObject(text)
            val content = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "") ?: ""
            if (content.isBlank()) throw LlmException("пустой ответ модели")
            return content
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            throw e
        } catch (e: Exception) {
            throw LlmException(explain(id, e))
        }
    }

    /** Запрос по приоритету: сначала нейросеть агента (если выбрана), затем остальные сверху вниз. */
    suspend fun chat(messages: List<Msg>, preferred: String): String {
        val ids = ArrayList<String>()
        if (preferred.isNotBlank() && Store.ready(preferred)) ids.add(preferred)
        for (id in Store.order()) if (Store.ready(id) && id !in ids) ids.add(id)
        if (ids.isEmpty()) throw LlmException("Не задан ни один ключ нейросети. Откройте настройки и вставьте ключ.")
        val errors = StringBuilder()
        for (i in ids.indices) {
            val id = ids[i]
            try {
                return chatWith(id, messages)
            } catch (e: LlmException) {
                Bus.log("Ошибка ${Store.def(id).title}: ${e.message}")
                if (e.rateLimited && i == ids.lastIndex) {
                    // Последняя надежда упёрлась в лимит: ждём и пробуем ещё раз.
                    delay(12_000)
                    try {
                        return chatWith(id, messages)
                    } catch (e2: LlmException) {
                        errors.append(Store.def(id).title).append(": ").append(e2.message).append('\n')
                    }
                } else {
                    errors.append(Store.def(id).title).append(": ").append(e.message).append('\n')
                }
            }
        }
        throw LlmException("Нейросеть не ответила. " + errors.toString().trim())
    }

    suspend fun listModels(id: String): List<String> {
        try {
            val base = base(id)
            if (base.isEmpty()) throw LlmException("не задан адрес API")
            val rb = Request.Builder().url("$base/models").get()
            val token = bearer(id)
            if (token.isNotEmpty()) rb.header("Authorization", "Bearer $token")
            val (code, text) = exec(client(id), rb.build())
            if (code !in 200..299) throw LlmException("HTTP $code: ${errText(text)}")
            val out = ArrayList<String>()
            val trimmed = text.trim()
            val arr: JSONArray? = if (trimmed.startsWith("[")) JSONArray(trimmed) else {
                val j = JSONObject(trimmed)
                j.optJSONArray("data") ?: j.optJSONArray("models")
            }
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i)
                    val name = if (o != null) o.optString("id").ifBlank { o.optString("name") } else arr.optString(i)
                    if (name.isNotBlank()) out.add(name.removePrefix("models/"))
                }
            }
            return out.distinct().sorted()
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            throw e
        } catch (e: Exception) {
            throw LlmException(explain(id, e))
        }
    }
}
