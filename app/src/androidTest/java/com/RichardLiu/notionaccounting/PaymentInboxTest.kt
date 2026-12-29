package com.RichardLiu.notionaccounting

import android.app.Notification
import android.os.Process
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Local objects only. No payment app installation, system access grant or real notifications. */
internal fun syntheticReceipt(
    app: PaymentApp = PaymentApp.WECHAT,
    id: Int = 4,
    stamp: Long = System.currentTimeMillis(),
    modify: Notification.() -> Unit = {},
): StatusBarNotification {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val n =
        Notification.Builder(context, "sample")
            .setContentTitle(if (app == PaymentApp.WECHAT) "微信支付" else "支付成功")
            .setContentText(if (app == PaymentApp.WECHAT) "支付成功，付款金额：￥12.30" else "人民币 1,234.56 元")
            .setSmallIcon(R.drawable.ic_quick_entry)
            .build()
            .apply(modify)
    return StatusBarNotification(
        app.id,
        app.id,
        id,
        null,
        Process.myUid(),
        Process.myPid(),
        0,
        n,
        Process.myUserHandle(),
        stamp,
    )
}

@RunWith(AndroidJUnit4::class)
class PaymentInboxTest {
    @Test
    fun ignoresConversationsBundlesAndStaleEvents() {
        fun read(block: Notification.() -> Unit) =
            paymentFrom(syntheticReceipt(stamp = 100, modify = block), 101)
        assertEquals(Payment(PaymentApp.WECHAT, 1230), read {})
        assertEquals(
            Payment(PaymentApp.ALIPAY, 123456),
            paymentFrom(syntheticReceipt(PaymentApp.ALIPAY, stamp = 100), 101),
        )
        assertNull(read { category = Notification.CATEGORY_MESSAGE })
        assertNull(read { flags = flags or Notification.FLAG_GROUP_SUMMARY })
        assertNull(read { flags = flags or Notification.FLAG_ONGOING_EVENT })
        assertNull(read { extras.putString(Notification.EXTRA_CONVERSATION_TITLE, "微信支付") })
        assertNull(read { extras.putString(Notification.EXTRA_MESSAGES, "") })
        assertNull(
            read { extras.putCharSequenceArray(Notification.EXTRA_TEXT_LINES, arrayOf("x")) }
        )
        assertNull(read { extras.putCharSequence(Notification.EXTRA_BIG_TEXT, "退款成功") })
        assertNull(read { extras.clear() })
        assertNull(paymentFrom(syntheticReceipt(stamp = 100), 120101))
        assertNull(paymentFrom(syntheticReceipt(stamp = 100), 99))
        val valid = syntheticReceipt(stamp = 100)
        for ((pkg, user) in
            listOf(
                "other" to valid.user,
                valid.packageName to UserHandle.getUserHandleForUid(Process.myUid() + 100000),
            )) {
            val other =
                StatusBarNotification(
                    pkg,
                    pkg,
                    1,
                    null,
                    Process.myUid(),
                    Process.myPid(),
                    0,
                    valid.notification,
                    user,
                    100,
                )
            assertNull(paymentFrom(other, 101))
        }
    }

    @Test
    fun distinctReceiptsSurviveButRepeatedUpdatesReplayAndExpiryDoNot() {
        var now = 0L
        val box = PaymentInbox { now }
        val wx = Payment(PaymentApp.WECHAT, 2234)
        val ali = Payment(PaymentApp.ALIPAY, 2234)
        val first = requireNotNull(box.offer(3, wx))
        assertNull(box.offer(3, wx))
        val second = requireNotNull(box.offer(4, wx))
        val third = requireNotNull(box.offer(3, ali))
        assertNotEquals(first, second)
        assertNotNull(box.offer(3, wx.copy(fen = 2235)))
        assertEquals(wx, box.lookup(first))
        box.forget(first)
        assertNull(box.lookup(first))
        assertNull(box.offer(3, wx))
        assertEquals(wx, box.lookup(second))
        assertEquals(ali, box.lookup(third))
        now = 30_000L
        assertNotNull(box.offer(3, wx))
        now = PaymentInbox.LIFETIME
        assertNull(box.lookup(second))
        assertNull(box.lookup(third))
        val last = requireNotNull(box.offer(88, wx))
        box.clear()
        assertNull(box.lookup(last))
        assertNull(PaymentInbox().lookup(last))
    }

    @Test
    fun outstandingAlertsAreBounded() {
        val box = PaymentInbox { 0 }
        val pay = Payment(PaymentApp.ALIPAY, 500L)
        val pending = List(8) { requireNotNull(box.offer(it, pay)) }
        assertNull(box.offer(9, pay))
        box.forget(pending.first())
        assertNotNull(box.offer(9, pay))
    }
}
