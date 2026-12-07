package app.yadro.assistant

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Главный экран: ядро по центру, строка ввода внизу, маленькая кнопка настроек. */
class MainActivity : Activity() {

    companion object {
        @Volatile
        var visible = false
    }

    private val scope = MainScope()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var orb: OrbView
    private lateinit var replyView: TextView
    private lateinit var statusView: TextView
    private lateinit var input: EditText
    private lateinit var actionBtn: ImageButton
    private lateinit var chip: TextView

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var shownReply = 0L
    private val fade = Runnable { hideReply(1600) }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable {
        val g = GradientDrawable()
        g.cornerRadius = dp(radiusDp).toFloat()
        g.setColor(color)
        return g
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        val root = FrameLayout(this)
        root.setBackgroundColor(0xFF07080B.toInt())

        orb = OrbView(this)
        orb.setOnClickListener { onOrbTap() }
        root.addView(orb, FrameLayout.LayoutParams(match, match))

        replyView = TextView(this)
        replyView.setTextColor(0xFFF0F2F7.toInt())
        replyView.textSize = 17f
        replyView.gravity = Gravity.CENTER
        replyView.setLineSpacing(dp(3).toFloat(), 1f)
        replyView.maxLines = 14
        replyView.movementMethod = ScrollingMovementMethod()
        replyView.background = rounded(0xD9101218.toInt(), 22)
        replyView.setPadding(dp(20), dp(16), dp(20), dp(16))
        replyView.visibility = View.GONE
        replyView.setOnClickListener { hideReply(250) }
        val lpReply = FrameLayout.LayoutParams(match, wrap, Gravity.CENTER)
        lpReply.leftMargin = dp(22)
        lpReply.rightMargin = dp(22)
        lpReply.bottomMargin = dp(60)
        root.addView(replyView, lpReply)

        statusView = TextView(this)
        statusView.setTextColor(0xFF7C8294.toInt())
        statusView.textSize = 13f
        statusView.gravity = Gravity.CENTER
        val lpStatus = FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM)
        lpStatus.bottomMargin = dp(86)
        lpStatus.leftMargin = dp(24)
        lpStatus.rightMargin = dp(24)
        root.addView(statusView, lpStatus)

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.background = rounded(0xFF12141A.toInt(), 28)
        bar.setPadding(dp(8), dp(4), dp(6), dp(4))

        chip = TextView(this)
        chip.setTextColor(0xFF5AAAFF.toInt())
        chip.textSize = 13f
        chip.background = rounded(0xFF1B2230.toInt(), 16)
        chip.setPadding(dp(11), dp(7), dp(11), dp(7))
        chip.maxLines = 1
        chip.setOnClickListener { pickAgent() }
        bar.addView(chip, LinearLayout.LayoutParams(wrap, wrap))

        input = EditText(this)
        input.background = null
        input.hint = "Напишите задачу"
        input.setHintTextColor(0xFF5B6070.toInt())
        input.setTextColor(0xFFF0F2F7.toInt())
        input.textSize = 16f
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.imeOptions = EditorInfo.IME_ACTION_SEND
        input.setPadding(dp(10), dp(10), dp(6), dp(10))
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendTyped()
                true
            } else {
                false
            }
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                refreshActionIcon()
            }

            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        bar.addView(input, LinearLayout.LayoutParams(0, wrap, 1f))

        actionBtn = ImageButton(this)
        actionBtn.background = null
        actionBtn.setColorFilter(0xFF5AAAFF.toInt())
        actionBtn.setOnClickListener {
            if (input.text.toString().isBlank()) startListening() else sendTyped()
        }
        bar.addView(actionBtn, LinearLayout.LayoutParams(dp(46), dp(46)))

        val lpBar = FrameLayout.LayoutParams(match, wrap, Gravity.BOTTOM)
        lpBar.leftMargin = dp(12)
        lpBar.rightMargin = dp(12)
        lpBar.bottomMargin = dp(14)
        root.addView(bar, lpBar)

        val settings = ImageButton(this)
        settings.background = null
        settings.setImageResource(R.drawable.ic_settings)
        settings.setColorFilter(0xFF5B6070.toInt())
        settings.contentDescription = "Настройки"
        settings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        val lpSet = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END)
        lpSet.topMargin = dp(8)
        lpSet.rightMargin = dp(8)
        root.addView(settings, lpSet)

        setContentView(root)
        refreshActionIcon()

        AgentService.ensure(this)
        askFirstPermissions()

        scope.launch { Bus.reply.collect { checkReply() } }
        scope.launch { Bus.status.collect { updateStatus() } }
        scope.launch { Bus.state.collect { updateStatus() } }
    }

    private fun askFirstPermissions() {
        if (Store.bool("asked_perms")) return
        Store.setBool("asked_perms", true)
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        chip.text = Store.currentAgent().name
        updateStatus()
        checkReply()
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(fade)
        try {
            recognizer?.destroy()
        } catch (e: Exception) {
        }
        recognizer = null
        scope.cancel()
        super.onDestroy()
    }

    // ---------- Ответ поверх ядра ----------

    private fun checkReply() {
        if (!visible) return
        val r = Bus.reply.value ?: return
        if (r.id == shownReply) return
        if (System.currentTimeMillis() - r.id > 120_000) return
        shownReply = r.id
        handler.removeCallbacks(fade)
        replyView.animate().cancel()
        replyView.text = r.text
        replyView.setTextColor(if (r.error) 0xFFFFB4B4.toInt() else 0xFFF0F2F7.toInt())
        replyView.scrollTo(0, 0)
        replyView.alpha = 0f
        replyView.visibility = View.VISIBLE
        replyView.animate().alpha(1f).setDuration(300).start()
        val hold = (7000L + r.text.length * 70L).coerceAtMost(45_000L)
        handler.postDelayed(fade, hold)
    }

    private fun hideReply(duration: Long) {
        handler.removeCallbacks(fade)
        replyView.animate().cancel()
        replyView.animate().alpha(0f).setDuration(duration).withEndAction {
            replyView.visibility = View.GONE
        }.start()
    }

    private fun updateStatus() {
        val s = Bus.status.value
        statusView.text = when {
            s.isNotEmpty() -> s
            Bus.state.value == CoreState.LISTENING -> "Слушаю"
            !Store.anyReady() -> "Откройте настройки и вставьте ключ нейросети"
            ScreenService.instance == null -> "Включите специальные возможности в настройках"
            else -> ""
        }
    }

    private fun refreshActionIcon() {
        val empty = input.text.toString().isBlank()
        actionBtn.setImageResource(if (empty) R.drawable.ic_mic else R.drawable.ic_send)
        actionBtn.contentDescription = if (empty) "Говорить" else "Отправить"
    }

    // ---------- Задачи ----------

    private fun sendTyped() {
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(input.windowToken, 0)
        input.clearFocus()
        TaskManager.submit(text, Source.UI)
    }

    private fun onOrbTap() {
        when {
            TaskManager.active() > 0 -> TaskManager.stopAll("Остановлено.")
            listening -> stopListening()
            else -> startListening()
        }
    }

    private fun pickAgent() {
        val agents = Store.agents()
        val names = agents.map { it.name + if (it.screen) "" else " (только фон)" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Кто выполняет задачи")
            .setItems(names) { _, i ->
                Store.set("current_agent", agents[i].id)
                chip.text = agents[i].name
            }
            .show()
    }

    // ---------- Голос ----------

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startListening()
        }
    }

    private fun startListening() {
        if (listening) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 10)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            Bus.say("На телефоне нет службы распознавания речи. Установите приложение Google или пишите задачи текстом.", true)
            return
        }
        Voice.stop()
        try {
            val r: SpeechRecognizer = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(speechListener)
                recognizer = it
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            listening = true
            Bus.state.value = CoreState.LISTENING
            r.startListening(intent)
        } catch (e: Exception) {
            listening = false
            restoreState()
            Bus.say("Не удалось включить микрофон: ${e.message}", true)
        }
    }

    private fun stopListening() {
        listening = false
        try {
            recognizer?.cancel()
        } catch (e: Exception) {
        }
        restoreState()
    }

    private fun restoreState() {
        if (Bus.state.value == CoreState.LISTENING) {
            Bus.state.value = if (TaskManager.active() > 0) CoreState.WORKING else CoreState.IDLE
        }
    }

    private val speechListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val list = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val t = list?.firstOrNull() ?: return
            if (listening && t.isNotBlank()) Bus.status.value = t
        }

        override fun onResults(results: Bundle?) {
            listening = false
            Bus.status.value = ""
            restoreState()
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val t = list?.firstOrNull()?.trim() ?: ""
            if (t.isNotEmpty()) TaskManager.submit(t, Source.UI)
        }

        override fun onError(error: Int) {
            val was = listening
            listening = false
            Bus.status.value = ""
            restoreState()
            if (!was) return
            val msg = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Не расслышал. Коснитесь ядра и повторите."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Распознаванию речи нужен интернет."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет разрешения на микрофон."
                else -> "Распознавание речи не сработало (код $error)."
            }
            Bus.say(msg, true)
        }
    }
}
