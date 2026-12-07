package app.yadro.assistant

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.TextView
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Служба специальных возможностей: «глаза и руки» ассистента.
 * Читает элементы экрана, нажимает, вводит текст, листает. Также рисует «шторку»,
 * которая закрывает экран, пока ассистент работает в других приложениях.
 */
class ScreenService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: ScreenService? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private val nodes = HashMap<Int, AccessibilityNodeInfo>()

    private var curtain: View? = null
    private var curtainLp: WindowManager.LayoutParams? = null
    private var curtainText: TextView? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        removeCurtainNow()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        removeCurtainNow()
        super.onDestroy()
    }

    // ---------- Чтение экрана ----------

    private fun appRoot(): AccessibilityNodeInfo? {
        try {
            val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            val w = apps.firstOrNull { it.isFocused } ?: apps.firstOrNull { it.isActive } ?: apps.firstOrNull()
            val root = w?.root
            if (root != null) return root
        } catch (e: Exception) {
        }
        return try {
            rootInActiveWindow
        } catch (e: Exception) {
            null
        }
    }

    fun currentPackage(): String? = appRoot()?.packageName?.toString()

    fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun clean(s: CharSequence?): String =
        s?.toString()?.replace('\n', ' ')?.trim() ?: ""

    private fun labelOf(node: AccessibilityNodeInfo): String {
        if (node.isPassword) return "(поле пароля)"
        val parts = ArrayList<String>()
        val t = clean(node.text)
        val d = clean(node.contentDescription)
        val h = clean(node.hintText)
        if (t.isNotEmpty()) parts.add(t)
        if (d.isNotEmpty() && d != t) parts.add(d)
        if (h.isNotEmpty() && h != t && h != d) parts.add("подсказка: $h")
        return parts.joinToString(" | ").take(100)
    }

    /** Текстовый «снимок» экрана для нейросети: список элементов с номерами. */
    @Synchronized
    fun snapshot(): String {
        nodes.clear()
        val root = appRoot()
            ?: return "Экран недоступен: возможно, телефон заблокирован или экран выключен."
        val pkg = root.packageName?.toString() ?: ""
        if (pkg == packageName) {
            return "На экране открыт сам ассистент. Чтобы работать с другим приложением, используй open_app."
        }
        val label = appLabel(pkg)
        if (Safety.blockedPackage(pkg, label)) {
            return "ЗАПРЕЩЕНО: открыто приложение «$label» (банки, платежи, госуслуги). Ассистент не читает и не трогает такие приложения."
        }
        val sb = StringBuilder()
        sb.append("Приложение: ").append(label).append(" (").append(pkg).append(")\n")
        val stack = ArrayList<AccessibilityNodeInfo>()
        stack.add(root)
        var n = 0
        var visited = 0
        while (stack.isNotEmpty() && n < 140 && visited < 4000) {
            val node = stack.removeAt(stack.size - 1)
            visited++
            for (i in node.childCount - 1 downTo 0) {
                val c = try {
                    node.getChild(i)
                } catch (e: Exception) {
                    null
                }
                if (c != null) stack.add(c)
            }
            if (!node.isVisibleToUser) continue
            val text = labelOf(node)
            val interactive = node.isClickable || node.isLongClickable || node.isEditable || node.isScrollable || node.isCheckable
            if (!interactive && text.isEmpty()) continue
            n++
            nodes[n] = node
            val cls = node.className?.toString()?.substringAfterLast('.') ?: "View"
            sb.append('[').append(n).append("] ").append(cls)
            if (text.isNotEmpty()) sb.append(" \"").append(text).append('"')
            val flags = ArrayList<String>()
            if (node.isClickable) flags.add("нажимается")
            if (node.isEditable) flags.add(if (node.isPassword) "пароль, ввод запрещён" else "поле ввода")
            if (node.isScrollable) flags.add("листается")
            if (node.isCheckable) flags.add(if (node.isChecked) "включено" else "выключено")
            if (node.isFocused) flags.add("в фокусе")
            if (flags.isNotEmpty()) sb.append(" (").append(flags.joinToString(", ")).append(')')
            sb.append('\n')
        }
        if (n == 0) sb.append("(на экране нет читаемых элементов: игра, видео, карта или защищённое окно)\n")
        if (n >= 140) sb.append("(показана часть экрана; пролистай, чтобы увидеть остальное)\n")
        return sb.toString()
    }

    @Synchronized
    private fun node(id: Int): AccessibilityNodeInfo? = nodes[id]

    /** Подпись и техническое имя элемента: нужны для проверки «опасная ли кнопка». */
    fun describe(id: Int): Pair<String, String>? {
        val nd = node(id) ?: return null
        var label = labelOf(nd)
        if (label.isEmpty()) {
            // У кнопки без подписи берём подписи вложенных элементов.
            val parts = ArrayList<String>()
            try {
                for (i in 0 until min(nd.childCount, 6)) {
                    val c = nd.getChild(i) ?: continue
                    val l = labelOf(c)
                    if (l.isNotEmpty()) parts.add(l)
                }
            } catch (e: Exception) {
            }
            label = parts.joinToString(" ").take(100)
        }
        return Pair(label, nd.viewIdResourceName ?: "")
    }

    private fun min(a: Int, b: Int): Int = if (a < b) a else b

    /** Текст, набранный сейчас в полях ввода (показываем в вопросе перед отправкой). */
    @Synchronized
    fun inputPreview(): String {
        val parts = ArrayList<String>()
        for (nd in nodes.values) {
            try {
                if (nd.isEditable && !nd.isPassword) {
                    val t = clean(nd.text)
                    if (t.isNotEmpty()) parts.add(t.take(200))
                }
            } catch (e: Exception) {
            }
        }
        return parts.distinct().joinToString(" / ")
    }

    // ---------- Действия ----------

    suspend fun tap(id: Int, long: Boolean): Boolean {
        val nd = node(id) ?: return false
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var cur: AccessibilityNodeInfo? = nd
        var depth = 0
        while (cur != null && depth < 6) {
            val can = if (long) cur.isLongClickable else cur.isClickable
            if (can && cur.performAction(action)) return true
            cur = cur.parent
            depth++
        }
        val r = Rect()
        nd.getBoundsInScreen(r)
        if (r.isEmpty) return false
        val p = Path()
        p.moveTo(r.exactCenterX(), r.exactCenterY())
        return gesture(p, if (long) 700L else 60L)
    }

    suspend fun setText(id: Int, text: String): String {
        val nd = node(id) ?: return "Нет элемента с таким номером. Сначала посмотри экран."
        var target: AccessibilityNodeInfo? = if (nd.isEditable) nd else null
        if (target == null) {
            tap(id, false)
            delay(500)
            target = try {
                findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            } catch (e: Exception) {
                null
            }
        }
        if (target == null || !target.isEditable) return "Это не поле ввода."
        if (target.isPassword) return "ЗАПРЕЩЕНО: ассистент не вводит пароли."
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        return if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "OK" else "Не удалось ввести текст в это поле."
    }

    fun pressEnter(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val f: AccessibilityNodeInfo? = try {
            findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } catch (e: Exception) {
            null
        }
        if (f == null) return false
        return f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    suspend fun scroll(down: Boolean): Boolean {
        val root = appRoot() ?: return false
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        val stack = ArrayList<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        val r = Rect()
        while (stack.isNotEmpty() && visited < 3000) {
            val nd = stack.removeAt(stack.size - 1)
            visited++
            if (nd.isScrollable && nd.isVisibleToUser) {
                nd.getBoundsInScreen(r)
                val area = r.width().toLong() * r.height().toLong()
                if (area > bestArea) {
                    bestArea = area
                    best = nd
                }
            }
            for (i in 0 until nd.childCount) {
                val c = try {
                    nd.getChild(i)
                } catch (e: Exception) {
                    null
                }
                if (c != null) stack.add(c)
            }
        }
        val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (best != null && best.performAction(action)) return true
        val dm = resources.displayMetrics
        val x = dm.widthPixels / 2f
        val from = dm.heightPixels * (if (down) 0.72f else 0.30f)
        val to = dm.heightPixels * (if (down) 0.30f else 0.72f)
        val p = Path()
        p.moveTo(x, from)
        p.lineTo(x, to)
        return gesture(p, 350L)
    }

    private suspend fun gesture(path: Path, duration: Long): Boolean {
        setCurtainTouchable(false)
        delay(140)
        try {
            return suspendCancellableCoroutine<Boolean> { cont ->
                val g = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
                    .build()
                val started = dispatchGesture(g, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                }, main)
                if (!started && cont.isActive) cont.resume(false)
            }
        } finally {
            main.postDelayed({ applyCurtainTouchable(true) }, 120)
        }
    }

    fun launch(intent: Intent): Boolean = try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        true
    } catch (e: Exception) {
        Bus.log("Не удалось открыть: ${e.message}")
        false
    }

    // ---------- Шторка ----------

    fun showCurtain(text: String) {
        main.post {
            if (curtain != null) {
                curtainText?.text = text
                return@post
            }
            try {
                val wm = getSystemService(WINDOW_SERVICE) as WindowManager
                val root = FrameLayout(this)
                root.setBackgroundColor(0xF5050608.toInt())
                val orb = OrbView(this)
                root.addView(orb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                val d = resources.displayMetrics.density
                val tv = TextView(this)
                tv.text = text
                tv.setTextColor(0xFFB8BCC8.toInt())
                tv.textSize = 15f
                tv.gravity = Gravity.CENTER
                tv.setPadding((24 * d).toInt(), 0, (24 * d).toInt(), 0)
                val lpText = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
                lpText.bottomMargin = (110 * d).toInt()
                root.addView(tv, lpText)
                val hint = TextView(this)
                hint.text = "Коснитесь экрана, чтобы остановить"
                hint.setTextColor(0xFF6B7080.toInt())
                hint.textSize = 13f
                hint.gravity = Gravity.CENTER
                val lpHint = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
                lpHint.bottomMargin = (64 * d).toInt()
                root.addView(hint, lpHint)
                root.setOnClickListener { TaskManager.stopAll("Остановлено.") }
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT
                )
                wm.addView(root, lp)
                curtain = root
                curtainLp = lp
                curtainText = tv
            } catch (e: Exception) {
                Bus.log("Шторка не показана: ${e.message}")
            }
        }
    }

    fun hideCurtain() {
        main.post { removeCurtainNow() }
    }

    private fun removeCurtainNow() {
        val v = curtain ?: return
        curtain = null
        curtainLp = null
        curtainText = null
        try {
            (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v)
        } catch (e: Exception) {
        }
    }

    private fun setCurtainTouchable(touchable: Boolean) {
        main.post { applyCurtainTouchable(touchable) }
    }

    /** На время жеста шторка пропускает касания сквозь себя, иначе жест попал бы в неё. */
    private fun applyCurtainTouchable(touchable: Boolean) {
        val v = curtain ?: return
        val lp = curtainLp ?: return
        try {
            lp.flags = if (touchable) {
                lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            (getSystemService(WINDOW_SERVICE) as WindowManager).updateViewLayout(v, lp)
        } catch (e: Exception) {
        }
    }
}
