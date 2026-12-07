package app.yadro.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Настройки: разрешения, ключи нейросетей и приоритет, агенты, Telegram, поведение, журнал. */
class SettingsActivity : Activity() {

    private val scope = MainScope()
    private lateinit var scroll: ScrollView
    private lateinit var root: LinearLayout

    private val colText = 0xFFF0F2F7.toInt()
    private val colMuted = 0xFF8A90A2.toInt()
    private val colHint = 0xFF5B6070.toInt()
    private val colAccent = 0xFF5AAAFF.toInt()
    private val colCard = 0xFF12141A.toInt()
    private val colOk = 0xFF58D6A0.toInt()
    private val colBad = 0xFFFF8A8A.toInt()

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scroll = ScrollView(this)
        scroll.setBackgroundColor(0xFF07080B.toInt())
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(18), dp(16), dp(48))
        scroll.addView(root, ViewGroup.LayoutParams(match, wrap))
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onPause() {
        super.onPause()
        TelegramBot.start()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    // ---------- Кирпичики интерфейса ----------

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable {
        val g = GradientDrawable()
        g.cornerRadius = dp(radiusDp).toFloat()
        g.setColor(color)
        return g
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        t.setTextColor(color)
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        return t
    }

    private fun section(title: String, note: String = "") {
        val t = label(title, 20f, colText, true)
        val lp = LinearLayout.LayoutParams(match, wrap)
        lp.topMargin = dp(26)
        lp.bottomMargin = dp(4)
        root.addView(t, lp)
        if (note.isNotEmpty()) {
            val n = label(note, 13f, colMuted)
            val lpn = LinearLayout.LayoutParams(match, wrap)
            lpn.bottomMargin = dp(6)
            root.addView(n, lpn)
        }
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = rounded(colCard, 18)
        c.setPadding(dp(14), dp(12), dp(14), dp(12))
        val lp = LinearLayout.LayoutParams(match, wrap)
        lp.topMargin = dp(8)
        root.addView(c, lp)
        return c
    }

    private fun row(): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        return r
    }

    private fun pill(text: String, primary: Boolean = false, onClick: () -> Unit): TextView {
        val t = label(text, 14f, if (primary) 0xFF06101C.toInt() else colText)
        t.gravity = Gravity.CENTER
        t.background = rounded(if (primary) colAccent else 0xFF23262F.toInt(), 14)
        t.setPadding(dp(14), dp(9), dp(14), dp(9))
        t.setOnClickListener { onClick() }
        return t
    }

    private fun gap(parent: LinearLayout, child: View, top: Int = 8) {
        val lp = LinearLayout.LayoutParams(wrap, wrap)
        lp.topMargin = dp(top)
        parent.addView(child, lp)
    }

    private fun field(
        hint: String,
        value: String,
        secret: Boolean = false,
        multi: Boolean = false,
        number: Boolean = false,
        onChange: (String) -> Unit
    ): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setTextColor(colText)
        e.setHintTextColor(colHint)
        e.textSize = 15f
        e.inputType = when {
            secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            number -> InputType.TYPE_CLASS_NUMBER
            multi -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        e.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                onChange(s?.toString() ?: "")
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        return e
    }

    private fun check(text: String, key: String, def: Boolean): CheckBox {
        val c = CheckBox(this)
        c.text = text
        c.setTextColor(colText)
        c.textSize = 14f
        c.isChecked = Store.bool(key, def)
        c.setOnCheckedChangeListener { _, v -> Store.setBool(key, v) }
        return c
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (e2: Exception) {
            }
        }
    }

    // ---------- Сборка экрана ----------

    private fun render() {
        val y = scroll.scrollY
        root.removeAllViews()
        root.addView(label("Настройки", 26f, colText, true))
        permissions()
        providers()
        agents()
        telegram()
        behavior()
        limits()
        journal()
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun permRow(parent: LinearLayout, name: String, ok: Boolean, action: () -> Unit) {
        val r = row()
        val t = label((if (ok) "✓  " else "✕  ") + name, 15f, if (ok) colOk else colBad)
        r.addView(t, LinearLayout.LayoutParams(0, wrap, 1f))
        if (!ok) r.addView(pill("Выдать", true) { action() })
        val lp = LinearLayout.LayoutParams(match, wrap)
        lp.topMargin = dp(6)
        lp.bottomMargin = dp(6)
        parent.addView(r, lp)
    }

    private fun permissions() {
        section("Разрешения", "Все пункты должны стать зелёными.")
        val c = card()
        val pkgUri = Uri.parse("package:$packageName")

        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        permRow(c, "Микрофон", mic) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1) }

        val notif = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        permRow(c, "Уведомления", notif) {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }

        permRow(c, "Специальные возможности", ScreenService.instance != null) {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        permRow(c, "Поверх других приложений", Settings.canDrawOverlays(this)) {
            open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri))
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        permRow(c, "Работа в фоне без ограничений батареи", pm.isIgnoringBatteryOptimizations(packageName)) {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
        }

        c.addView(
            label(
                "Если «Специальные возможности» не включаются и телефон пишет «Настройка недоступна»: откройте карточку приложения, нажмите три точки в углу и выберите «Разрешить ограниченные настройки». Потом вернитесь сюда. Если кнопка «Выдать» не срабатывает, выдайте разрешение в карточке приложения.",
                13f, colMuted
            )
        )
        gap(c, pill("Открыть карточку приложения") {
            open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
        })
    }

    private fun providers() {
        section(
            "Нейросети",
            "Достаточно одного ключа. Порядок задаёт приоритет: сначала верхняя, при ошибке или лимите следующая. Ключи хранятся зашифрованно и только на этом телефоне."
        )
        val order = Store.order()
        for ((index, id) in order.withIndex()) providerCard(id, index, order)
    }

    private fun move(order: List<String>, id: String, delta: Int) {
        val list = ArrayList(order)
        val i = list.indexOf(id)
        val j = i + delta
        if (i < 0 || j < 0 || j >= list.size) return
        list[i] = list[j]
        list[j] = id
        Store.setOrder(list)
        render()
    }

    private fun providerCard(id: String, index: Int, order: List<String>) {
        val def = Store.def(id)
        val c = card()
        val head = row()
        val ready = Store.ready(id)
        head.addView(
            label("${index + 1}. ${def.title}", 16f, if (ready) colText else colMuted, true),
            LinearLayout.LayoutParams(0, wrap, 1f)
        )
        val lpUp = LinearLayout.LayoutParams(wrap, wrap)
        lpUp.rightMargin = dp(6)
        head.addView(pill("▲") { move(order, id, -1) }, lpUp)
        head.addView(pill("▼") { move(order, id, 1) })
        c.addView(head)

        if (id == "custom") {
            c.addView(field("Адрес API, например https://host/v1", Store.str("base_custom")) { Store.set("base_custom", it.trim()) })
            c.addView(label("Подходит любой сервис, совместимый с форматом OpenAI (chat/completions).", 12f, colMuted))
        }
        c.addView(field(def.keyHint, Store.key(id), secret = true) { Store.set("key_$id", it.trim()) })
        val modelField = field("Модель", Store.str("model_$id").ifBlank { def.defaultModel }) { Store.set("model_$id", it.trim()) }
        c.addView(modelField)

        val result = label("", 13f, colMuted)
        val btns = row()
        val test = pill("Проверить ключ", true) {
            result.setTextColor(colMuted)
            result.text = "Проверяю..."
            scope.launch {
                try {
                    val r = Llm.chatWith(id, listOf(Msg("user", "Ответь одним словом: работает")))
                    result.setTextColor(colOk)
                    result.text = "Работает. Ответ модели: ${r.trim().take(60)}"
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    result.setTextColor(colBad)
                    result.text = "Не работает: ${e.message}"
                }
            }
        }
        val list = pill("Список моделей") {
            result.setTextColor(colMuted)
            result.text = "Загружаю список..."
            scope.launch {
                try {
                    val models = Llm.listModels(id)
                    if (models.isEmpty()) {
                        result.text = "Сервер не вернул список. Впишите название модели вручную."
                    } else {
                        result.text = "Моделей: ${models.size}"
                        val items = models.toTypedArray()
                        AlertDialog.Builder(this@SettingsActivity)
                            .setTitle("Выберите модель")
                            .setItems(items) { _, i -> modelField.setText(items[i]) }
                            .show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    result.setTextColor(colBad)
                    result.text = "Не удалось: ${e.message}"
                }
            }
        }
        val lpTest = LinearLayout.LayoutParams(wrap, wrap)
        lpTest.rightMargin = dp(8)
        btns.addView(test, lpTest)
        btns.addView(list)
        val lpBtns = LinearLayout.LayoutParams(match, wrap)
        lpBtns.topMargin = dp(6)
        c.addView(btns, lpBtns)
        gap(c, result, 6)

        if (id == "gigachat") {
            c.addView(check("Не проверять сертификат Сбера (проще, но менее безопасно)", "giga_insecure", false))
            c.addView(
                label(
                    "Android не доверяет сертификату Минцифры, на котором работает GigaChat. Либо включите эту галочку, либо установите корневой сертификат Минцифры в телефон.",
                    12f, colMuted
                )
            )
            c.addView(field("Scope (обычно GIGACHAT_API_PERS)", Store.str("giga_scope")) { Store.set("giga_scope", it.trim()) })
        }
    }

    private fun agents() {
        section(
            "Агенты",
            "У каждого своя роль. Экраном управляет один агент за раз, остальные ждут очереди. Агенты «только фон» (поиск, чтение) работают одновременно с ними. Агент может поручать подзадачи другим. В строке ввода можно писать «@Имя задача»."
        )
        val all = Store.agents()
        for (a in all) {
            val c = card()
            c.addView(label(a.name, 16f, colText, true))
            if (a.role.isNotBlank()) c.addView(label(a.role, 13f, colMuted))
            val providerTitle = if (a.provider.isBlank()) "нейросеть по приоритету" else Store.def(a.provider).title
            c.addView(label((if (a.screen) "Управляет экраном" else "Только фон") + " · " + providerTitle, 12f, colAccent))
            val r = row()
            val lpE = LinearLayout.LayoutParams(wrap, wrap)
            lpE.rightMargin = dp(8)
            r.addView(pill("Изменить") { editAgent(a) }, lpE)
            if (all.size > 1) {
                r.addView(pill("Удалить") {
                    AlertDialog.Builder(this)
                        .setMessage("Удалить агента «${a.name}»?")
                        .setPositiveButton("Удалить") { _, _ ->
                            Store.saveAgents(Store.agents().filter { it.id != a.id })
                            render()
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                })
            }
            val lpR = LinearLayout.LayoutParams(match, wrap)
            lpR.topMargin = dp(8)
            c.addView(r, lpR)
        }
        val add = pill("Добавить агента", true) { editAgent(null) }
        val lp = LinearLayout.LayoutParams(wrap, wrap)
        lp.topMargin = dp(10)
        root.addView(add, lp)
    }

    private fun editAgent(existing: AgentCfg?) {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val name = field("Имя, например Секретарь", existing?.name ?: "") {}
        val role = field("Роль: что делает и как себя ведёт", existing?.role ?: "", multi = true) {}
        val screen = CheckBox(this)
        screen.text = "Может управлять экраном и приложениями"
        screen.isChecked = existing?.screen ?: true
        val ids = listOf("") + Store.PROVIDERS.map { it.id }
        val titles = listOf("Нейросеть по приоритету") + Store.PROVIDERS.map { it.title }
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, titles)
        val sel = ids.indexOf(existing?.provider ?: "")
        spinner.setSelection(if (sel >= 0) sel else 0)
        box.addView(name)
        box.addView(role)
        box.addView(screen)
        box.addView(spinner)
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Новый агент" else "Агент")
            .setView(box)
            .setPositiveButton("Сохранить") { _, _ ->
                val n = name.text.toString().trim().replace("@", "")
                if (n.isNotEmpty()) {
                    val pos = spinner.selectedItemPosition
                    val cfg = AgentCfg(
                        existing?.id ?: ("a" + System.currentTimeMillis()),
                        n,
                        role.text.toString().trim(),
                        screen.isChecked,
                        if (pos in ids.indices) ids[pos] else ""
                    )
                    val list = ArrayList(Store.agents())
                    val at = list.indexOfFirst { it.id == cfg.id }
                    if (at >= 0) list[at] = cfg else list.add(cfg)
                    Store.saveAgents(list)
                    render()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun telegram() {
        section(
            "Telegram",
            "Необязательно. Создайте бота у @BotFather, вставьте его токен и отправляйте задачи телефону сообщениями. Итог и вопросы придут в тот же чат."
        )
        val c = card()
        c.addView(field("Токен бота", Store.str("tg_token"), secret = true) { Store.set("tg_token", it.trim()) })
        val chat = Store.str("tg_chat")
        if (chat.isNotEmpty()) {
            c.addView(label("Бот привязан к вашему чату ($chat) и слушается только вас.", 13f, colOk))
            gap(c, pill("Отвязать") {
                Store.set("tg_chat", "")
                render()
            })
        } else {
            c.addView(label("Код привязки: ${Store.pairCode()}", 18f, colAccent, true))
            c.addView(
                label(
                    "Вставьте токен, вернитесь на главный экран, затем отправьте этот код своему боту. После этого бот будет слушаться только вас.",
                    13f, colMuted
                )
            )
        }
    }

    private fun behavior() {
        section("Поведение")
        val c = card()
        c.addView(check("Озвучивать ответы голосом", "tts", true))
        c.addView(check("Шторка: закрывать экран, пока ассистент работает в приложениях", "curtain", true))
        c.addView(check("Читать страницы из поиска в фоне без подтверждения", "fetch_free", false))
        c.addView(label("Максимум шагов на одну задачу (от 5 до 60)", 13f, colMuted))
        c.addView(field("25", Store.str("max_steps"), number = true) { Store.set("max_steps", it.trim()) })
        c.addView(label("Дополнительно запрещённые приложения и сайты: слова через запятую", 13f, colMuted))
        c.addView(field("например: галерея, заметки", Store.str("block_words")) { Store.set("block_words", it) })
    }

    private fun limits() {
        section("Что невозможно")
        val c = card()
        c.addView(
            label(
                "• Капчи, «я не робот», вход по паролю и коду из СМС ассистент не проходит.\n" +
                    "• Банки, платежи и Госуслуги закрыты намеренно, и они сами прячут экран от таких программ.\n" +
                    "• Игры, видео, карты и картинки он не видит: читает только текст и кнопки.\n" +
                    "• Работа в приложениях идёт на настоящем экране: телефон должен быть разблокирован, и в это время им нельзя пользоваться. Шторка только скрывает происходящее.\n" +
                    "• Качество зависит от нейросети: слабые и бесплатные модели ошибаются и упираются в лимиты.\n" +
                    "• Оболочки Xiaomi, Huawei, Samsung выгружают фоновые приложения: разрешите автозапуск и работу без ограничений.",
                13f, colMuted
            )
        )
    }

    private fun journal() {
        section("Журнал", "Последние шаги ассистента. Помогает понять, что пошло не так. Хранится только до перезапуска приложения.")
        val c = card()
        val log = label(Bus.logText().ifBlank { "Пока пусто." }, 12f, colMuted)
        log.typeface = Typeface.MONOSPACE
        log.setTextIsSelectable(true)
        val r = row()
        val lpA = LinearLayout.LayoutParams(wrap, wrap)
        lpA.rightMargin = dp(8)
        r.addView(pill("Обновить") { log.text = Bus.logText().ifBlank { "Пока пусто." } }, lpA)
        r.addView(pill("Очистить") {
            Bus.clearLog()
            log.text = "Пока пусто."
        })
        c.addView(r)
        gap(c, log, 10)
    }
}
