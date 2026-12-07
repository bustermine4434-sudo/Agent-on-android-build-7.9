package app.yadro.assistant

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Действия, которые нейросеть может вызвать. Здесь же стоят все проверки безопасности. */
object Tools {
    private const val NO_SERVICE = "Служба специальных возможностей «Ядро» выключена, поэтому управлять экраном нельзя. Сообщи пользователю, что её нужно включить в настройках приложения."
    private const val DENIED = "Пользователь НЕ РАЗРЕШИЛ это действие (или не ответил). Не повторяй его и не ищи обходной путь. Заверши задачу и сообщи, на чём остановился."
    private const val BLOCKED = "ЗАПРЕЩЕНО: банки, платежи и госуслуги ассистенту недоступны. Не пытайся снова, сообщи об этом пользователю."

    /** Приложения с значком на рабочем столе: название и пакет. */
    fun apps(): List<Pair<String, String>> {
        val pm = App.ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return try {
            pm.queryIntentActivities(intent, 0)
                .map { Pair(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
                .filter { it.second != App.ctx.packageName }
                .distinctBy { it.second }
                .sortedBy { it.first.lowercase() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun start(intent: Intent): Boolean {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            val s = ScreenService.instance
            if (s != null) s.startActivity(intent) else App.ctx.startActivity(intent)
            true
        } catch (e: Exception) {
            Bus.log("Не удалось запустить: ${e.message}")
            false
        }
    }

    suspend fun exec(action: String, a: JSONObject, task: Task, depth: Int): String {
        return when (action) {
            "web_search" -> {
                val q = a.optString("query").trim()
                if (q.isEmpty()) "Нужен параметр query." else Web.search(q)
            }
            "fetch_page" -> fetchPage(a, task)
            "set_alarm" -> setAlarm(a)
            "set_timer" -> setTimer(a)
            "ask_user" -> {
                val q = a.optString("question").trim()
                if (q.isEmpty()) {
                    "Нужен параметр question."
                } else {
                    val ans = Confirm.text(q, task.top())
                    if (ans.isNullOrBlank()) "Пользователь не ответил." else "Ответ пользователя: $ans"
                }
            }
            "delegate" -> delegate(a, task, depth)
            "wait" -> {
                delay(a.optInt("seconds", 2).coerceIn(1, 15) * 1000L)
                if (task.agent.screen && ScreenService.instance != null && task.top().usedScreen) "Подождал.\n" + after(ScreenService.instance!!) else "Подождал."
            }
            "list_apps", "open_app", "open_url", "read_screen", "tap", "long_tap", "type", "enter", "scroll", "back", "home" ->
                screen(action, a, task)
            else -> "Неизвестное действие «$action». Используй только действия из списка."
        }
    }

    private fun useScreen(task: Task, s: ScreenService) {
        val top = task.top()
        top.usedScreen = true
        if (Store.bool("curtain", true)) s.showCurtain("${task.agent.name} работает")
    }

    private fun blockedNow(s: ScreenService): Boolean {
        val pkg = s.currentPackage() ?: return false
        if (pkg == App.ctx.packageName) return false
        return Safety.blockedPackage(pkg, s.appLabel(pkg))
    }

    /** Снимок экрана после действия. Если оказались в запрещённом приложении, сразу уходим домой. */
    private fun after(s: ScreenService): String {
        if (blockedNow(s)) {
            s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            return BLOCKED
        }
        return "Экран сейчас:\n" + s.snapshot()
    }

    private suspend fun screen(action: String, a: JSONObject, task: Task): String {
        if (!task.agent.screen) return "Этому агенту не разрешено управлять экраном. Реши задачу фоновыми действиями или сообщи, что нужен другой агент."
        if (action == "list_apps") {
            return "Установленные приложения: " + apps().take(200).joinToString(", ") { it.first }
        }
        val s = ScreenService.instance ?: return NO_SERVICE
        val top = task.top()
        if (action == "open_app") return openApp(a, task, s)
        if (action == "open_url") return openUrl(a, task, s)

        if (blockedNow(s)) {
            s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            return BLOCKED
        }
        useScreen(task, s)
        val pkg = s.currentPackage() ?: ""
        val appName = if (pkg.isEmpty()) "" else s.appLabel(pkg)

        when (action) {
            "read_screen" -> return s.snapshot()
            "tap", "long_tap" -> {
                val id = a.optInt("id", -1)
                val d = s.describe(id)
                    ?: return "Нет элемента №$id. Номера действуют только для последнего снимка экрана. Вызови read_screen."
                if (Safety.dangerous(d.first, d.second) || a.optBoolean("dangerous", false)) {
                    val name = d.first.ifBlank { "кнопку без подписи" }
                    val preview = s.inputPreview()
                    var q = "Нажать «$name» в приложении «$appName»?"
                    if (preview.isNotEmpty()) q += "\nТекст: ${preview.take(300)}"
                    if (!Confirm.yesNo(q, top)) return DENIED
                }
                val ok = s.tap(id, action == "long_tap")
                delay(1100)
                return (if (ok) "Нажато." else "Не удалось нажать этот элемент.") + "\n" + after(s)
            }
            "type" -> {
                val id = a.optInt("id", -1)
                val text = a.optString("text")
                val res = s.setText(id, text)
                delay(600)
                return (if (res == "OK") "Текст введён." else res) + "\n" + after(s)
            }
            "enter" -> {
                if (Safety.isMessenger(pkg)) {
                    val preview = s.inputPreview()
                    var q = "Нажать «Ввод» в приложении «$appName»? Это может отправить сообщение."
                    if (preview.isNotEmpty()) q += "\nТекст: ${preview.take(300)}"
                    if (!Confirm.yesNo(q, top)) return DENIED
                }
                val ok = s.pressEnter()
                delay(1300)
                return (if (ok) "Ввод нажат." else "Клавиша «Ввод» здесь недоступна. Нажми кнопку поиска или отправки на экране.") + "\n" + after(s)
            }
            "scroll" -> {
                val down = a.optString("dir", "down").lowercase() != "up"
                val ok = s.scroll(down)
                delay(800)
                return (if (ok) "Пролистано." else "Листать больше некуда.") + "\n" + after(s)
            }
            "back" -> {
                s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                delay(900)
                return "Назад.\n" + after(s)
            }
            "home" -> {
                s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                delay(900)
                return "Открыт домашний экран."
            }
        }
        return "Неизвестное действие."
    }

    private suspend fun openApp(a: JSONObject, task: Task, s: ScreenService): String {
        val name = a.optString("name").trim()
        if (name.isEmpty()) return "Нужен параметр name."
        val all = apps()
        val low = name.lowercase()
        val hit = all.firstOrNull { it.first.lowercase() == low }
            ?: all.firstOrNull { it.first.lowercase().startsWith(low) }
            ?: all.firstOrNull { it.first.lowercase().contains(low) }
            ?: all.firstOrNull { it.second.lowercase().contains(low) }
            ?: return "Приложение «$name» не найдено. Вызови list_apps, чтобы увидеть точные названия."
        if (Safety.blockedPackage(hit.second, hit.first)) return BLOCKED
        val intent = App.ctx.packageManager.getLaunchIntentForPackage(hit.second)
            ?: return "Приложение «${hit.first}» нельзя запустить."
        useScreen(task, s)
        if (!s.launch(intent)) return "Не удалось открыть «${hit.first}»."
        delay(2000)
        return "Открыто «${hit.first}».\n" + after(s)
    }

    private fun normalizeUrl(raw: String): String? {
        var u = raw.trim()
        if (u.isEmpty()) return null
        if (!u.contains("://")) u = "https://$u"
        val low = u.lowercase()
        if (!low.startsWith("http://") && !low.startsWith("https://")) return null
        return u
    }

    private suspend fun openUrl(a: JSONObject, task: Task, s: ScreenService): String {
        val url = normalizeUrl(a.optString("url")) ?: return "Нужен параметр url с адресом http(s)."
        if (Safety.blockedUrl(url)) return BLOCKED
        if (!Confirm.yesNo("Открыть ссылку в браузере?\n${url.take(200)}", task.top())) return DENIED
        useScreen(task, s)
        if (!s.launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)))) return "Не удалось открыть ссылку."
        delay(3000)
        return "Ссылка открыта.\n" + after(s)
    }

    private suspend fun fetchPage(a: JSONObject, task: Task): String {
        val url = normalizeUrl(a.optString("url")) ?: return "Нужен параметр url с адресом http(s)."
        if (Safety.blockedUrl(url)) return BLOCKED
        if (!Store.bool("fetch_free", false)) {
            if (!Confirm.yesNo("Прочитать страницу в фоне?\n${url.take(200)}", task.top())) return DENIED
        }
        return try {
            Web.fetch(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "Не удалось прочитать страницу: ${e.message}. Возможно, сайт защищён от автоматического чтения."
        }
    }

    private fun setAlarm(a: JSONObject): String {
        val h = a.optInt("hour", -1)
        val m = a.optInt("minute", 0)
        if (h !in 0..23 || m !in 0..59) return "Нужны hour (0-23) и minute (0-59)."
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, h)
            .putExtra(AlarmClock.EXTRA_MINUTES, m)
            .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", "Ядро"))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val hh = h.toString().padStart(2, '0')
        val mm = m.toString().padStart(2, '0')
        return if (start(intent)) "Будильник на $hh:$mm передан приложению «Часы»."
        else "Не удалось поставить будильник: на телефоне нет подходящего приложения часов или запуск из фона запрещён."
    }

    private fun setTimer(a: JSONObject): String {
        val sec = a.optInt("seconds", -1)
        if (sec !in 1..86400) return "Нужен параметр seconds от 1 до 86400."
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, sec)
            .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label", "Ядро"))
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (start(intent)) "Таймер на $sec сек. запущен."
        else "Не удалось запустить таймер: нет подходящего приложения часов или запуск из фона запрещён."
    }

    private suspend fun delegate(a: JSONObject, task: Task, depth: Int): String {
        if (depth >= 2) return "Слишком длинная цепочка агентов. Сделай это сам."
        val name = a.optString("agent").trim()
        val others = Store.agents().filter { it.id != task.agent.id }
        val sub = others.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return "Нет агента «$name». Доступны: " + others.joinToString(", ") { it.name }
        val text = a.optString("task").trim()
        if (text.isEmpty()) return "Нужен параметр task."
        val child = Task(task.id, text, task.source, sub, task.lockHeld || task.agent.screen, task)
        Bus.log("${task.agent.name} поручает агенту ${sub.name}: $text")
        val res = AgentRunner.run(child, depth + 1)
        return "Ответ агента «${sub.name}»: $res"
    }
}
