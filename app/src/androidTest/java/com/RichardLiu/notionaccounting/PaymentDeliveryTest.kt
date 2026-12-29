package com.RichardLiu.notionaccounting

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaymentDeliveryTest {
    private val runner
        get() = InstrumentationRegistry.getInstrumentation()

    private val context
        get() = runner.targetContext

    private fun waitUntil(label: String, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        do {
            if (ok()) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < end)
        fail(label)
    }

    private fun alerts() =
        requireNotNull(context.getSystemService(NotificationManager::class.java))
            .activeNotifications
            .filter { it.notification.channelId == PaymentReminders.CHANNEL }

    // System UI inflates application RemoteViews. Their package and text search indexing
    // differ between platform versions, so inspect the rendered title or body directly.
    private fun alertRow(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        val text = node.text?.toString().orEmpty()
        if (
            node.isVisibleToUser &&
                (text.contains(context.getString(R.string.payment_title)) ||
                    text.contains(context.getString(R.string.payment_body)))
        )
            return node
        for (i in 0 until node.childCount) alertRow(node.getChild(i))?.let {
            return it
        }
        if (
            node.isVisibleToUser &&
                node.contentDescription?.contains(context.getString(R.string.payment_title)) == true
        )
            return node
        return null
    }

    private fun tapAlert() {
        val ui = runner.uiAutomation
        val info = ui.serviceInfo
        val oldFlags = info.flags
        try {
            info.flags = oldFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ui.serviceInfo = info
            assertTrue(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS))
            // Other windows can keep emitting accessibility events throughout the animation.
            // Wait for the specific notification's bounds to settle before injecting a tap.
            val bounds = Rect()
            var stableSince = 0L
            waitUntil("No payment alert in the system shade") {
                val item =
                    alertRow(ui.rootInActiveWindow)
                        ?: ui.windows.firstNotNullOfOrNull { alertRow(it.root) }
                if (item == null) {
                    bounds.setEmpty()
                    return@waitUntil false
                }
                val previous = Rect(bounds)
                item.getBoundsInScreen(bounds)
                val now = SystemClock.elapsedRealtime()
                if (bounds != previous) stableSince = now
                !bounds.isEmpty && now - stableSince >= 250
            }
            val start = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event =
                    MotionEvent.obtain(
                        start,
                        SystemClock.uptimeMillis(),
                        action,
                        bounds.exactCenterX(),
                        bounds.exactCenterY(),
                        0,
                    )
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    assertTrue(ui.injectInputEvent(event, true))
                } finally {
                    event.recycle()
                }
                if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(70)
            }
            waitUntil("The shade did not close") {
                ui.rootInActiveWindow?.packageName?.toString() == context.packageName
            }
        } finally {
            info.flags = oldFlags
            ui.serviceInfo = info
        }
    }

    @Test
    fun listenerStartsDisabledAndPrivate() {
        val component = ComponentName(context, PaymentNoticeListener::class.java)
        @Suppress("DEPRECATION")
        val service =
            context.packageManager.getServiceInfo(
                component,
                PackageManager.MATCH_DISABLED_COMPONENTS,
            )
        assertFalse(service.exported)
        assertEquals(
            android.Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE,
            service.permission,
        )
        if (
            context.packageManager.getComponentEnabledSetting(component) ==
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        )
            assertFalse(service.enabled)
        assertFalse(PaymentStatus().ready)
        assertFalse(PaymentStatus(true, true, false).ready)
        assertFalse(PaymentStatus(true, false, true).ready)
        assertFalse(PaymentStatus(true, true, true, false).ready)
    }

    /**
     * Explicit emulator-only check. Requires a disposable, offline .dev installation whose
     * permissions have already been enabled by the test operator. Never grants any permission.
     */
    @Test
    fun syntheticReceiptThroughTheSystemShade() {
        org.junit.Assume.assumeTrue(
            InstrumentationRegistry.getArguments().getString("paymentDelivery") == "true"
        )
        check(context.packageName.endsWith(".dev") && Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(
            android.provider.Settings.Global.getInt(
                context.contentResolver,
                android.provider.Settings.Global.AIRPLANE_MODE_ON,
                0,
            ) == 1
        )
        check(PaymentReminders.status(context).ready)
        check(alerts().isEmpty())
        ActivityScenario.launch(MainActivity::class.java).use { scene ->
            lateinit var vm: MobileModel
            scene.onActivity { vm = it.model }
            waitUntil("Local fixture did not load") {
                var loaded = false
                runner.runOnMainSync { loaded = vm.session.book != null }
                loaded
            }
            lateinit var before: accounting.model.Book
            scene.onActivity {
                check(vm.session.connection == null && vm.session.legacyLink == null)
                before = vm.session.current
                vm.select(3)
                val receipt = syntheticReceipt()
                PaymentReminders.posted(context, receipt)
                PaymentReminders.posted(context, receipt)
                PaymentReminders.posted(
                    context,
                    syntheticReceipt(id = 5) {
                        category = Notification.CATEGORY_MESSAGE
                    },
                )
                assertEquals("", vm.session.quick.amount)
            }
            waitUntil("Notification did not arrive") { alerts().isNotEmpty() }
            val notification = alerts().single().notification
            assertEquals(Notification.VISIBILITY_SECRET, notification.visibility)
            assertEquals(
                context.getString(R.string.payment_title),
                notification.extras.getCharSequence(Notification.EXTRA_TITLE),
            )
            assertEquals(
                context.getString(R.string.payment_body),
                notification.extras.getCharSequence(Notification.EXTRA_TEXT),
            )
            tapAlert()
            waitUntil("Tap did not reach the existing empty expense draft") {
                var ready = false
                runner.runOnMainSync {
                    ready = vm.tab == 0 && vm.session.quick.amount == "12.30"
                }
                ready && alerts().isEmpty()
            }
            scene.onActivity {
                assertSame(vm, it.model)
                assertSame(before, vm.session.current)
                PaymentReminders.posted(context, syntheticReceipt(PaymentApp.ALIPAY))
            }
            waitUntil("Second reminder did not arrive") { alerts().size == 1 }
            tapAlert()
            waitUntil("Existing draft was not protected") {
                var busy = false
                runner.runOnMainSync { busy = vm.session.message.contains("已保留当前草稿") }
                busy
            }
            scene.onActivity {
                assertEquals("12.30", vm.session.quick.amount)
                assertSame(before, vm.session.current)
                vm.session.quick.amount = ""
            }
            tapAlert()
            waitUntil("Retry did not fill the Alipay amount") {
                var ready = false
                runner.runOnMainSync { ready = vm.session.quick.amount == "1234.56" }
                ready && alerts().isEmpty()
            }
            scene.onActivity {
                assertTrue(vm.session.quick.expense)
                assertSame(before, vm.session.current)
                PaymentReminders.posted(context, syntheticReceipt(id = 13))
            }
            waitUntil("Last reminder did not arrive") { alerts().size == 1 }
            scene.onActivity { PaymentReminders.clear(context) }
            waitUntil("Pending alerts not cleared") { alerts().isEmpty() }
        }
    }
}
