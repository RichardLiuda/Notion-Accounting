package com.RichardLiu.notionaccounting

import android.app.Notification
import android.os.Process
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import java.util.UUID

internal enum class PaymentApp(val id: String, val label: String) {
    WECHAT("com.tencent.mm", "微信"),
    ALIPAY("com.eg.android.AlipayGphone", "支付宝");

    companion object {
        fun from(id: String) = entries.firstOrNull { it.id == id }
    }
}

internal data class Payment(val app: PaymentApp, val fen: Long)

/** Ignore chats, summaries, old events and other profiles before extracting any text. */
internal fun paymentFrom(sbn: StatusBarNotification, now: Long): Payment? {
    val app = PaymentApp.from(sbn.packageName) ?: return null
    if (sbn.user != Process.myUserHandle() || sbn.isOngoing || now - sbn.postTime !in 0..120_000L)
        return null
    val n = sbn.notification
    if (
        n.flags and Notification.FLAG_GROUP_SUMMARY != 0 ||
            n.category == Notification.CATEGORY_MESSAGE
    )
        return null
    val extras = n.extras ?: return null
    if (
        extras.containsKey(Notification.EXTRA_MESSAGES) ||
            extras.containsKey(Notification.EXTRA_CONVERSATION_TITLE) ||
            extras.containsKey(Notification.EXTRA_TEXT_LINES) ||
            n.actions?.any { !it.remoteInputs.isNullOrEmpty() } == true
    )
        return null
    val title = extras.getCharSequence(Notification.EXTRA_TITLE) ?: return null
    val body =
        extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)
            ?: return null
    if (
        title.length !in 1..PaymentNoticeParser.MAX_TITLE_LENGTH ||
            body.length !in 1..PaymentNoticeParser.MAX_TEXT_LENGTH
    )
        return null
    val fen = PaymentNoticeParser.parse(app.id, title.toString(), body.toString()) ?: return null
    return Payment(app, fen)
}

/**
 * Owned by the main thread (including the notification callbacks). No receipt text, amount or
 * merchant identifier goes into an Intent, the notification, preferences, a database or a log.
 */
internal class PaymentInbox(private val now: () -> Long = SystemClock::elapsedRealtime) {
    companion object {
        const val LIFETIME = 10 * 60_000L
        private const val REPEAT = 30_000L
        private const val CAPACITY = 8
    }

    private data class Item(val payment: Payment, val issued: Long)

    private data class Event(val keyHash: Int, val app: PaymentApp, val amountHash: Int)

    private val pending = linkedMapOf<String, Item>()
    private val recent = linkedMapOf<Event, Long>()

    fun expire() {
        val time = now()
        recent.entries.removeAll { time - it.value >= REPEAT }
        pending.entries.removeAll { time - it.value.issued >= LIFETIME }
    }

    fun offer(keyHash: Int, payment: Payment): String? {
        expire()
        val time = now()
        // A service may update its notification several times. Don't merge two different
        // purchases just because they have equal amounts.
        val event = Event(keyHash, payment.app, payment.fen.hashCode())
        if (event in recent || pending.size >= CAPACITY || recent.size >= 4 * CAPACITY) return null
        recent[event] = time
        val token = UUID.randomUUID().toString()
        pending[token] = Item(payment, time)
        return token
    }

    fun lookup(token: String): Payment? {
        val item = pending[token] ?: return null
        if (now() - item.issued in 0 until LIFETIME) return item.payment
        forget(token)
        return null
    }

    fun forget(token: String) {
        pending.remove(token)
    }

    fun clear() {
        pending.clear()
        recent.clear()
    }
}
