package app.yadro.assistant

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Вопросы пользователю поверх любого экрана: подтверждение опасного действия (Да/Нет) или уточнение текстом.
 * Без ответа за 2 минуты считается отказом.
 */
object Confirm {
    private class Pending(val result: CompletableDeferred<String?>, val isText: Boolean) {
        var view: View? = null
        var wm: WindowManager? = null
    }

    private val pending = ConcurrentHashMap<Int, Pending>()
    private val seq = AtomicInteger()
    private val main = Handler(Looper.getMainLooper())

    suspend fun yesNo(question: String, task: Task): Boolean = ask(question, task, false) == "yes"

    suspend fun text(question: String, task: Task): String? = ask(question, task, true)

    fun resolve(id: Int, value: String?) {
        pending[id]?.result?.complete(value)
    }

    /** Ответ из Telegram на текстовый вопрос ассистента. */
    fun answerText(text: String): Boolean {
        for (p in pending.values) {
            if (p.isText && !p.result.isCompleted) {
                p.result.complete(text)
                return true
            }
        }
        return false
    }

    fun cancelAll() {
        for (p in pending.values) p.result.complete(null)
    }

    private suspend fun ask(question: String, task: Task, isText: Boolean): String? {
        val id = seq.incrementAndGet()
        val p = Pending(CompletableDeferred(), isText)
        pending[id] = p
        Bus.log("Вопрос пользователю: $question")
        try {
            val shown = CompletableDeferred<Boolean>()
            main.post { shown.complete(show(id, p, question)) }
            val overlay = shown.await()
            val viaTelegram = task.source == Source.TELEGRAM && TelegramBot.bound()
            if (viaTelegram) {
                if (isText) TelegramBot.send("Вопрос: $question\nОтветьте сообщением.") else TelegramBot.sendConfirm(id, question)
            }
            if (!overlay && !viaTelegram) {
                Bus.log("Нельзя показать вопрос: нет разрешения «Поверх других приложений»")
                return null
            }
            if (task.source == Source.UI) Voice.speak(question)
            val answer = withTimeoutOrNull(120_000) { p.result.await() }
            Bus.log("Ответ пользователя: ${answer ?: "нет ответа"}")
            return answer
        } finally {
            pending.remove(id)
            main.post { hide(p) }
        }
    }

    private fun hide(p: Pending) {
        val v = p.view ?: return
        p.view = null
        try {
            p.wm?.removeView(v)
        } catch (e: Exception) {
        }
    }

    private fun pill(ctx: Context, text: String, bg: Int, fg: Int): TextView {
        val d = ctx.resources.displayMetrics.density
        val t = TextView(ctx)
        t.text = text
        t.setTextColor(fg)
        t.textSize = 16f
        t.gravity = Gravity.CENTER
        t.setPadding((18 * d).toInt(), (13 * d).toInt(), (18 * d).toInt(), (13 * d).toInt())
        val shape = GradientDrawable()
        shape.cornerRadius = 14 * d
        shape.setColor(bg)
        t.background = shape
        return t
    }

    /** Рисует окно вопроса. Возвращает false, если показать его нельзя. */
    private fun show(id: Int, p: Pending, question: String): Boolean {
        try {
            val service = ScreenService.instance
            val ctx: Context = service ?: App.ctx
            val type: Int
            if (service != null) {
                type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            } else {
                if (!Settings.canDrawOverlays(App.ctx)) return false
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            }
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val d = ctx.resources.displayMetrics.density

            val root = FrameLayout(ctx)
            root.setBackgroundColor(0xD9000000.toInt())
            root.isClickable = true

            val card = LinearLayout(ctx)
            card.orientation = LinearLayout.VERTICAL
            val pad = (22 * d).toInt()
            card.setPadding(pad, pad, pad, pad)
            val shape = GradientDrawable()
            shape.cornerRadius = 22 * d
            shape.setColor(0xFF14161C.toInt())
            shape.setStroke((1 * d).toInt(), 0xFF2A2E3A.toInt())
            card.background = shape

            val title = TextView(ctx)
            title.text = if (p.isText) "Ядро спрашивает" else "Нужно подтверждение"
            title.setTextColor(0xFF8A90A2.toInt())
            title.textSize = 13f
            card.addView(title)

            val body = TextView(ctx)
            body.text = question
            body.setTextColor(0xFFF0F2F7.toInt())
            body.textSize = 17f
            body.maxLines = 12
            val lpBody = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lpBody.topMargin = (10 * d).toInt()
            lpBody.bottomMargin = (18 * d).toInt()
            card.addView(body, lpBody)

            var input: EditText? = null
            if (p.isText) {
                val e = EditText(ctx)
                e.setTextColor(0xFFF0F2F7.toInt())
                e.setHintTextColor(0xFF6B7080.toInt())
                e.hint = "Ваш ответ"
                e.textSize = 16f
                e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                val lpIn = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lpIn.bottomMargin = (14 * d).toInt()
                card.addView(e, lpIn)
                input = e
            }

            val row = LinearLayout(ctx)
            row.orientation = LinearLayout.HORIZONTAL
            val no = pill(ctx, if (p.isText) "Отмена" else "Нет", 0xFF23262F.toInt(), 0xFFE0E3EA.toInt())
            val yes = pill(ctx, if (p.isText) "Ответить" else "Да", 0xFF5AAAFF.toInt(), 0xFF06101C.toInt())
            val lpNo = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            lpNo.rightMargin = (6 * d).toInt()
            val lpYes = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            lpYes.leftMargin = (6 * d).toInt()
            row.addView(no, lpNo)
            row.addView(yes, lpYes)
            card.addView(row)

            val field = input
            no.setOnClickListener { resolve(id, if (p.isText) null else "no") }
            yes.setOnClickListener {
                if (p.isText) resolve(id, field?.text?.toString()?.trim() ?: "") else resolve(id, "yes")
            }

            val lpCard = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            lpCard.leftMargin = (22 * d).toInt()
            lpCard.rightMargin = (22 * d).toInt()
            root.addView(card, lpCard)

            var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            if (!p.isText) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                flags,
                PixelFormat.TRANSLUCENT
            )
            if (p.isText) lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            wm.addView(root, lp)
            p.view = root
            p.wm = wm
            return true
        } catch (e: Exception) {
            Bus.log("Окно вопроса не показано: ${e.message}")
            return false
        }
    }
}
