package app.yadro.assistant

import java.net.URI

/** Жёсткие правила безопасности. Проверяются кодом, а не нейросетью: модель не может их обойти. */
object Safety {
    private val pkgWords = listOf(
        "bank", "sber", "tinkoff", "tbank", "vtb", "alfa", "raiffeisen", "gazprom", "gosuslugi", "rostel",
        "nalog", "ru.mos.", "wallet", "mirpay", "nspk", "yoomoney", "yoo.money", "qiwi", "paypal", "sovcom",
        "rshb", "psbank", "otkritie", "uralsib", "homecredit", "binance", "bybit", "crypto", "broker", "invest",
        "samsungpay", "spay", "webmoney", "payment"
    )
    private val labelWords = listOf(
        "банк", "bank", "госуслуг", "налог", "кошел", "wallet", "пэй", "инвест", "брокер", "сбербанк", "тинькофф",
        "втб", "мир pay", "юмоней", "qiwi", "paypal"
    )
    private val urlWords = listOf(
        "gosuslugi", "esia.", "sber", "tbank", "tinkoff", "vtb.", "alfabank", "nalog", "bank", "wallet",
        "mos.ru", "paypal", "yoomoney", "qiwi", "binance", "bybit", "pay.", "payment", "checkout"
    )
    private val payWord = Regex("\\bpay\\b")

    private val dangerRu = listOf(
        "отправ", "оплат", "купить", "покуп", "заказать", "оформить", "удал", "стереть", "очистить", "перевести деньги",
        "подписаться", "опубликовать", "позвонить", "вызов", "сбросить", "выйти из аккаунта", "подтвердить заказ", "пополнить"
    )
    private val dangerEn = Regex("\\b(send|pay|buy|purchase|order|checkout|delete|remove|erase|subscribe|publish|post|call|reset|donate|transfer)\\b")
    private val dangerId = listOf("send", "delete", "remove", "pay", "buy", "purchase", "checkout", "submit")

    private val messengerWords = listOf(
        "telegram", "whatsapp", "viber", "messag", "mms", "sms", "vkontakte", "vk.", "mail", ".gm", "max", "signal",
        "discord", "skype", "instagram", "twitter", "threads", "ok.android", "chat", "dialer", "contacts"
    )

    private fun extraWords(): List<String> =
        Store.str("block_words").lowercase().split(',').map { it.trim() }.filter { it.length >= 3 }

    fun blockedPackage(pkg: String, label: String): Boolean {
        val p = pkg.lowercase()
        val l = label.lowercase()
        if (pkgWords.any { p.contains(it) }) return true
        if (labelWords.any { l.contains(it) }) return true
        if (payWord.containsMatchIn(l)) return true
        if (extraWords().any { p.contains(it) || l.contains(it) }) return true
        return false
    }

    fun blockedUrl(url: String): Boolean {
        val host = try {
            (URI(url.trim()).host ?: url).lowercase()
        } catch (e: Exception) {
            url.lowercase()
        }
        if (urlWords.any { host.contains(it) }) return true
        if (extraWords().any { host.contains(it) }) return true
        return false
    }

    /** Кнопка похожа на опасную (отправка, оплата, удаление, звонок...). */
    fun dangerous(label: String, viewId: String): Boolean {
        val l = label.lowercase()
        if (dangerRu.any { l.contains(it) }) return true
        if (dangerEn.containsMatchIn(l)) return true
        val id = viewId.substringAfterLast('/').lowercase()
        if (id.isNotEmpty() && dangerId.any { id.contains(it) }) return true
        return false
    }

    /** В мессенджерах и почте клавиша Ввод может отправить сообщение. */
    fun isMessenger(pkg: String): Boolean {
        val p = pkg.lowercase()
        return messengerWords.any { p.contains(it) }
    }
}
