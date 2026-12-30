package com.RichardLiu.notionaccounting

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

internal data class PaymentStatus(
    val enabled: Boolean = false,
    val access: Boolean = false,
    val notifications: Boolean = false,
    val channel: Boolean = true,
) {
    val ready
        get() = enabled && notifications && channel && access

    val needsAttention
        get() = enabled && !ready

    val summary
        get() =
            when {
                !enabled -> "已关闭"
                !notifications -> "需允许通知"
                !channel -> "通知类别已关闭"
                !access -> "需通知使用权"
                else -> "已开启"
            }
}

internal enum class PaymentSetting {
    ACCESS,
    ALERTS,
}

internal object PaymentReminders {
    const val EXTRA = "paymentTicket"
    const val CHANNEL = "payment-receipts"
    private const val TAG = "payment-review"
    private val inbox = PaymentInbox()
    private val handler = Handler(Looper.getMainLooper())

    private fun listener(context: Context) =
        ComponentName(context, PaymentNoticeListener::class.java)

    fun status(context: Context): PaymentStatus {
        val component = listener(context)
        if (
            context.packageManager.getComponentEnabledSetting(component) !=
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        )
            return PaymentStatus()
        val manager =
            context.getSystemService(NotificationManager::class.java) ?: return PaymentStatus(true)
        val granted = runCatching {
            if (Build.VERSION.SDK_INT >= 27) manager.isNotificationListenerAccessGranted(component)
            else
                context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        }
            .getOrDefault(false)
        return PaymentStatus(
            enabled = true,
            access = granted,
            notifications = manager.areNotificationsEnabled(),
            channel =
                manager.getNotificationChannel(CHANNEL)?.importance !=
                    NotificationManager.IMPORTANCE_NONE,
        )
    }

    fun enable(context: Context, on: Boolean) {
        if (on) {
            val channel =
                NotificationChannel(
                    CHANNEL,
                    context.getString(R.string.payment_channel),
                    NotificationManager.IMPORTANCE_HIGH,
                )
            channel.lockscreenVisibility = NotificationCompat.VISIBILITY_SECRET
            context
                .getSystemService(NotificationManager::class.java)
                ?.createNotificationChannel(channel)
        }
        context.packageManager.setComponentEnabledSetting(
            listener(context),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        if (!on) clear(context)
    }

    /** Only this feature's reminders are cancelled, including any left by an earlier process. */
    fun clear(context: Context) {
        inbox.clear()
        handler.removeCallbacksAndMessages(null)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications
            .filter { it.tag == TAG }
            .forEach {
                manager.cancel(it.tag, it.id)
            }
    }

    fun settings(context: Context, option: PaymentSetting): List<Intent> = buildList {
        if (option == PaymentSetting.ACCESS) {
            if (Build.VERSION.SDK_INT >= 30)
                add(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(
                            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                            listener(context).flattenToString(),
                        )
                )
            add(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } else {
            if (status(context).notifications)
                add(
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
                )
            add(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            )
        }
    }

    // Called only on the main thread. Filter the package before touching the notification bundle.
    fun posted(context: Context, sbn: StatusBarNotification) {
        if (PaymentApp.from(sbn.packageName) == null || !status(context).ready) return
        val payment = paymentFrom(sbn, System.currentTimeMillis()) ?: return
        if (
            Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
        )
            return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val token = inbox.offer(sbn.key.hashCode(), payment) ?: return
        val app = context.applicationContext
        // One distinct, immutable operation per alert. A draft can block a tap, so leave the
        // alert available until prefill succeeds, the user dismisses it, or the ticket expires.
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
        // The system may log tags, actions and IDs. Keep the private ticket in extras only.
        val id = token.hashCode()
        val tap =
            PendingIntent.getActivity(
                app,
                id,
                quickEntryIntent(app)
                    .putExtra(EXTRA, token)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                flags,
            )
        val dismiss =
            PendingIntent.getBroadcast(
                app,
                id,
                Intent(app, DismissPayment::class.java).putExtra(EXTRA, token),
                flags,
            )
        val alert =
            NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_quick_entry)
                .setContentTitle(app.getString(R.string.payment_title))
                .setContentText(app.getString(R.string.payment_body))
                .setContentIntent(tap)
                .setDeleteIntent(dismiss)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setLocalOnly(true)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(PaymentInbox.LIFETIME)
                .build()
        handler.postDelayed({ inbox.expire() }, PaymentInbox.LIFETIME)
        manager.notify(TAG, id, alert)
    }

    fun lookup(context: Context, token: String): Payment? =
        if (status(context).ready) inbox.lookup(token) else null

    fun dismiss(context: Context, token: String) {
        inbox.forget(token)
        context.getSystemService(NotificationManager::class.java)?.cancel(TAG, token.hashCode())
    }
}

class PaymentNoticeListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // An app controls its own notification extras. Drop malformed parcels without logging them.
        try {
            PaymentReminders.posted(this, sbn)
        } catch (_: RuntimeException) {
            // Includes invalid extras and notification access revoked during the callback.
        }
    }
}

class DismissPayment : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.getStringExtra(PaymentReminders.EXTRA)?.let { PaymentReminders.dismiss(context, it) }
    }
}
