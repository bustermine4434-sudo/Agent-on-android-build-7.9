package app.yadro.assistant

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore

data class ProviderDef(
    val id: String,
    val title: String,
    val baseUrl: String,
    val defaultModel: String,
    val keyHint: String
)

data class AgentCfg(
    val id: String,
    val name: String,
    val role: String,
    val screen: Boolean,
    val provider: String
)

/** Все настройки и ключи. Хранятся в зашифрованном файле (ключ шифрования лежит в Android Keystore). */
object Store {
    private const val FILE = "yadro_secure"

    val PROVIDERS = listOf(
        ProviderDef("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash", "Ключ API (aistudio.google.com)"),
        ProviderDef("groq", "Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile", "Ключ API (console.groq.com)"),
        ProviderDef("mistral", "Mistral", "https://api.mistral.ai/v1", "mistral-large-latest", "Ключ API (console.mistral.ai)"),
        ProviderDef("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openrouter/auto", "Ключ API (openrouter.ai)"),
        ProviderDef("gigachat", "GigaChat", "https://gigachat.devices.sberbank.ru/api/v1", "GigaChat", "Ключ авторизации (Authorization key)"),
        ProviderDef("custom", "Свой адрес API", "", "", "Ключ (если нужен)")
    )

    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = try {
            open(ctx)
        } catch (e: Exception) {
            // Файл или ключ повреждены (бывает после восстановления телефона): начинаем с чистого зашифрованного файла.
            try {
                ctx.deleteSharedPreferences(FILE)
            } catch (e2: Exception) {
            }
            try {
                val ks = KeyStore.getInstance("AndroidKeyStore")
                ks.load(null)
                ks.deleteEntry("_androidx_security_master_key_")
            } catch (e2: Exception) {
            }
            open(ctx)
        }
    }

    private fun open(ctx: Context): SharedPreferences {
        val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        return EncryptedSharedPreferences.create(
            FILE,
            masterKey,
            ctx,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun str(key: String, def: String = ""): String = sp.getString(key, def) ?: def
    fun set(key: String, value: String) = sp.edit().putString(key, value).apply()
    fun bool(key: String, def: Boolean = false): Boolean = sp.getBoolean(key, def)
    fun setBool(key: String, value: Boolean) = sp.edit().putBoolean(key, value).apply()
    fun int(key: String, def: Int): Int = str(key).trim().toIntOrNull() ?: def

    fun def(id: String): ProviderDef = PROVIDERS.firstOrNull { it.id == id } ?: PROVIDERS.last()
    fun key(id: String): String = str("key_$id").trim()
    fun model(id: String): String = str("model_$id").trim().ifBlank { def(id).defaultModel }

    /** Порядок = приоритет: первым пробуем верхний. */
    fun order(): List<String> {
        val saved = str("order").split(',').map { it.trim() }.filter { id -> PROVIDERS.any { it.id == id } }
        val rest = PROVIDERS.map { it.id }.filter { it !in saved }
        return (saved + rest).distinct()
    }

    fun setOrder(ids: List<String>) = set("order", ids.joinToString(","))

    fun ready(id: String): Boolean =
        if (id == "custom") str("base_custom").isNotBlank() && model(id).isNotBlank()
        else key(id).isNotBlank()

    fun anyReady(): Boolean = PROVIDERS.any { ready(it.id) }

    fun agents(): List<AgentCfg> {
        val list = ArrayList<AgentCfg>()
        val raw = str("agents")
        if (raw.isNotBlank()) {
            try {
                val a = JSONArray(raw)
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    list.add(
                        AgentCfg(
                            o.optString("id"),
                            o.optString("name"),
                            o.optString("role"),
                            o.optBoolean("screen", true),
                            o.optString("provider")
                        )
                    )
                }
            } catch (e: Exception) {
                list.clear()
            }
        }
        if (list.isEmpty()) {
            list.add(AgentCfg("core", "Ядро", "Универсальный помощник: выполняет любые задачи в телефоне.", true, ""))
            list.add(AgentCfg("search", "Поисковик", "Ищет и проверяет информацию в интернете, кратко пересказывает найденное и называет источники. Экран не трогает, поэтому может работать одновременно с другими.", false, ""))
        }
        return list
    }

    fun saveAgents(list: List<AgentCfg>) {
        val a = JSONArray()
        for (g in list) {
            a.put(
                JSONObject().put("id", g.id).put("name", g.name).put("role", g.role)
                    .put("screen", g.screen).put("provider", g.provider)
            )
        }
        set("agents", a.toString())
    }

    fun currentAgent(): AgentCfg {
        val all = agents()
        return all.firstOrNull { it.id == str("current_agent") } ?: all.first()
    }

    /** Код, который надо отправить боту, чтобы привязать свой Telegram. */
    fun pairCode(): String {
        var c = str("tg_code")
        if (c.length != 6) {
            c = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
            set("tg_code", c)
        }
        return c
    }
}
