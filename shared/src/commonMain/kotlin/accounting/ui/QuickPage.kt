package accounting.ui

import accounting.model.Money
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** The primary action stays above the keyboard. Keep optional controls below the quick fields. */
@Composable
fun QuickPage() {
    val s = app
    val b = s.current
    val capture = s.quick
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val amountFocus = remember { FocusRequester() }
    val currency = capture.account.currency
    if (capture.focusAmount && LocalWindowInfo.current.isWindowFocused) {
        LaunchedEffect(capture) {
            amountFocus.requestFocus()
            keyboard?.show()
            capture.focusAmount = false
        }
    }

    fun endInput() {
        keyboard?.hide()
        focus.clearFocus(force = true)
    }

    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = pageInset)) {
            Column(
                Modifier.fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(top = 12.dp, bottom = 12.dp)
            ) {
                Segment(listOf("收入", "支出"), if (capture.expense) 1 else 0) {
                    if (!s.saving) capture.expense = it == 1
                }
                Gap(22)
                Label(
                    "金额 · $currency",
                    15,
                    palette.secondary,
                    modifier =
                        Modifier.fillMaxWidth()
                            .clickable(enabled = !s.saving) {
                                amountFocus.requestFocus()
                                keyboard?.show()
                            }
                            .padding(vertical = 4.dp),
                    align = TextAlign.Center,
                )
                Field(
                    capture.amount,
                    Money.text(0L, currency),
                    Modifier.fillMaxWidth(),
                    decimal = true,
                    size =
                        when {
                            capture.amount.length > 14 -> 22
                            capture.amount.length > 10 -> 30
                            capture.amount.length > 7 || largeText -> 38
                            else -> 48
                        },
                    label = "金额，$currency",
                    align = TextAlign.Center,
                    limit = 25,
                    focusRequester = amountFocus,
                ) {
                    if (!s.saving) capture.amount = it
                }
                if (capture.error.isNotEmpty()) {
                    Gap(4)
                    Label(
                        capture.error,
                        14,
                        palette.red,
                        modifier = Modifier.fillMaxWidth(),
                        align = TextAlign.Center,
                    )
                }
                Gap(24)
                Panel {
                    key(capture.expense) {
                        Picker("分类", capture.category, capture.tags.options()) {
                            if (!s.saving) capture.category = it
                        }
                    }
                    Rule()
                    Input("备注", capture.note, "选填") { if (!s.saving) capture.note = it }
                    if (b.activeAccounts.size > 1 || currency != b.settings.base) {
                        Rule()
                        Picker("账户", capture.account.id, b.activeAccounts.choices()) {
                            if (!s.saving) capture.selectedAccount = it
                        }
                    }
                }
                Gap(22)
                Panel {
                    Line("详细记账") {
                        endInput()
                        capture.details()
                    }
                }
                QuickNotices(::endInput)
            }
            Gap(8)
            Action(if (s.saving) "保存中" else capture.label, enabled = capture.ready) {
                endInput()
                capture.submit()
            }
            Gap(12)
        }
    }
}

@Composable
private fun QuickNotices(endInput: () -> Unit) {
    val s = app
    val b = s.current
    val android = LocalAndroid.current
    if (s.demo) {
        Gap(16)
        Panel {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Label("示例账本", 16, if (android) palette.text else palette.orange, medium)
                TextAction("退出体验") {
                    endInput()
                    s.demoMode(false)
                }
            }
        }
    } else if (s.legacyLink == null && s.connection == null && s.previousNotion.found) {
        Gap(16)
        Panel {
            Line("恢复旧版 Notion 配置", icon = Symbol.Cloud) {
                endInput()
                s.host.open("connect/legacy", "旧库检查", true)
            }
        }
    } else if (b.legacy.isNotEmpty()) {
        Gap(16)
        Panel {
            Line("旧账待核对", "${b.legacy.size} 笔", icon = Symbol.Folder, accent = palette.orange) {
                endInput()
                s.host.open("legacyReview", "旧账核对", true)
            }
        }
    }
    val due =
        remember(b, s.day) {
            b.occurrences(s.day).count { !it.completed && it.due <= s.day } +
                b.entries.count { it.pending && it.date <= s.day }
        }
    if (due > 0) {
        Gap(16)
        Panel {
            Line(
                "核对到账",
                "$due 笔",
                icon = Symbol.Clock,
                accent = if (android) palette.orange else palette.green,
            ) {
                endInput()
                s.host.open(Pages.PLANS, if (android) "收入计划" else "计划", false)
            }
        }
    }
}
