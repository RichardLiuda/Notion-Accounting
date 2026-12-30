package com.RichardLiu.notionaccounting

import accounting.ui.*
import androidx.compose.runtime.Composable

private const val TITLE = "开启付款提醒"
private const val DESCRIPTION = "微信和支付宝 · 人民币支出"
private const val PURPOSE = "付款成功后，轻点提醒预填金额。确认后才会记账。"
private const val PRIVACY = "通知使用权可读取其他应用的通知。本应用只处理微信和支付宝的付款通知，不读屏，不保存或上传通知原文。"
private const val LIMITS = "没有通知或无法识别金额时不会提醒。未打开的金额仅在内存保留 10 分钟，进程退出即清除。"
private const val REVOKE = "关闭提醒会停止监听并清除待处理提醒。你也可以在系统中撤销通知使用权。"

private fun PaymentStatus.accessText() = if (access) "已允许" else "前往授权"

private fun PaymentStatus.alertsText() =
    when {
        !notifications -> "允许通知"
        !channel -> "开启通知类别"
        else -> "已允许"
    }

internal fun GlassPage.paymentAlertsScreen() {
    val status = model.paymentStatus
    toggle(TITLE, status.enabled, DESCRIPTION, action = model::enablePayments)
    hint(PURPOSE)
    if (status.enabled) {
        section("系统权限")
        group {
            line(
                "发送提醒",
                status.alertsText(),
                icon = "Bell",
                tone = if (status.notifications && status.channel) "normal" else "orange",
            ) {
                model.paymentRequest?.invoke(PaymentSetting.ALERTS)
            }
            line(
                "通知使用权",
                status.accessText(),
                icon = "Eye",
                tone = if (status.access) "normal" else "orange",
            ) {
                model.paymentRequest?.invoke(PaymentSetting.ACCESS)
            }
        }
    }
    if (model.paymentSettingsError.isNotEmpty()) hint(model.paymentSettingsError, "orange")
    section("隐私与限制")
    hint(PRIVACY)
    hint(LIMITS)
    if (status.enabled) hint(REVOKE)
}

@Composable
internal fun PaymentAlertsPage(model: MobileModel) {
    val status = model.paymentStatus
    ScreenList {
        item {
            Panel { SwitchLine(TITLE, status.enabled, DESCRIPTION, model::enablePayments) }
            Hint(PURPOSE)
        }
        if (status.enabled)
            item {
                Section("系统权限")
                Panel {
                    Line(
                        "发送提醒",
                        status.alertsText(),
                        icon = Symbol.Bell,
                        valueColor =
                            if (status.notifications && status.channel) palette.secondary
                            else palette.orange,
                    ) {
                        model.paymentRequest?.invoke(PaymentSetting.ALERTS)
                    }
                    Rule(58)
                    Line(
                        "通知使用权",
                        status.accessText(),
                        icon = Symbol.Eye,
                        valueColor = if (status.access) palette.secondary else palette.orange,
                    ) {
                        model.paymentRequest?.invoke(PaymentSetting.ACCESS)
                    }
                }
            }
        if (model.paymentSettingsError.isNotEmpty())
            item { Hint(model.paymentSettingsError, palette.orange) }
        item {
            Section("隐私与限制")
            Hint(PRIVACY)
            Hint(LIMITS)
            if (status.enabled) Hint(REVOKE)
        }
    }
}
