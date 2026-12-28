package accounting.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/**
 * The host supplies the system bars. Keep the original three inputs visible before optional ledger
 * controls, and keep the submit action outside the scrollable part of the form.
 */
@Composable
fun QuickPage() {
    val s = app
    val b = s.current
    val capture = s.quick
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val scroll = rememberScrollState()
    var expanded by remember(capture.expense) { mutableStateOf(false) }
    var editingAmount by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf(false) }

    fun endInput() {
        keyboard?.hide()
        focus.clearFocus(force = true)
        expanded = false
    }

    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            Column(
                Modifier.fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(scroll)
                    .padding(top = 8.dp, bottom = 12.dp)
            ) {
                Panel {
                    Row(
                        Modifier.fillMaxWidth()
                            .selectableGroup()
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        QuickDirection(
                            "收入",
                            Symbol.Plus,
                            palette.blue,
                            !capture.expense,
                            !s.saving,
                        ) {
                            capture.expense = false
                        }
                        QuickDirection(
                            "支出",
                            Symbol.Close,
                            palette.red,
                            capture.expense,
                            !s.saving,
                        ) {
                            capture.expense = true
                        }
                    }
                }
                Gap(24)
                Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
                    QuickField(
                        Symbol.Bars,
                        capture.amount,
                        "金额",
                        decimal = true,
                        suffix =
                            if (b.activeAccounts.size > 1 || capture.account.currency != "CNY")
                                capture.account.currency
                            else "",
                        onFocus = {
                            editingAmount = it
                            if (it) expanded = false
                        },
                    ) {
                        if (!s.saving) capture.amount = it
                    }
                    if (capture.error.isNotEmpty()) Hint(capture.error, palette.red)
                    Gap(12)
                    Panel {
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clickable(enabled = !s.saving, role = Role.Button) {
                                    keyboard?.hide()
                                    focus.clearFocus(force = true)
                                    expanded = !expanded
                                }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconLine(Symbol.Bars, palette.secondary, 20)
                            Space(14)
                            Column(Modifier.weight(1f)) {
                                Label("分类", 12, palette.secondary)
                                Label(capture.category, 17, weight = medium)
                            }
                            IconLine(
                                if (expanded) Symbol.Close else Symbol.Expand,
                                palette.secondary,
                                18,
                            )
                        }
                        if (expanded) {
                            Rule()
                            Categories(capture.tags, capture.category) {
                                capture.category = it
                                expanded = false
                            }
                        }
                    }
                    Gap(12)
                    QuickField(
                        Symbol.Note,
                        capture.note,
                        "备注（可选）",
                        onFocus = {
                            editingNote = it
                            if (it) expanded = false
                        },
                    ) {
                        if (!s.saving) capture.note = it
                    }
                    if (b.activeAccounts.size > 1 || capture.account.currency != b.settings.base) {
                        Gap(12)
                        Panel {
                            Picker("账户", capture.account.id, b.activeAccounts.choices()) {
                                capture.selectedAccount = it
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextAction("详细记账", enabled = !s.saving) {
                            endInput()
                            capture.details()
                        }
                        if (editingAmount || editingNote) TextAction("收起键盘") { endInput() }
                    }
                }
                QuickNotices(::endInput)
            }
            Gap(8)
            Action(
                if (s.saving) "保存中" else capture.label,
                danger = capture.expense,
                enabled = capture.ready,
            ) {
                endInput()
                capture.submit()
            }
            Gap(12)
        }
    }
}

@Composable
private fun RowScope.QuickDirection(
    title: String,
    symbol: Symbol,
    tint: Color,
    active: Boolean,
    enabled: Boolean,
    apply: () -> Unit,
) {
    val ink = if (active) tint else palette.secondary
    Column(
        Modifier.weight(1f)
            .clip(softShape)
            .selectable(active, enabled, role = Role.RadioButton, onClick = apply)
            .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val bg = if (active) tint.copy(alpha = if (palette.dark) .24f else .13f) else palette.canvas
        Box(Modifier.size(56.dp).background(bg, CircleShape), contentAlignment = Alignment.Center) {
            IconLine(symbol, ink, 24, if (active) 2.4f else 1.9f)
        }
        Gap(6)
        Label(title, 15, ink, if (active) semi else medium)
    }
}

@Composable
private fun QuickField(
    symbol: Symbol,
    value: String,
    label: String,
    decimal: Boolean = false,
    suffix: String = "",
    onFocus: (Boolean) -> Unit,
    update: (String) -> Unit,
) {
    Panel {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 16.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconLine(symbol, palette.secondary, 20)
            Space(14)
            Field(
                value,
                label,
                modifier = Modifier.weight(1f).onFocusChanged { onFocus(it.isFocused) },
                decimal = decimal,
                size = if (decimal && value.isNotBlank()) 22 else 17,
                limit = if (decimal) 25 else 800,
                changed = update,
            )
            if (suffix.isNotBlank()) {
                Space(6)
                Label(suffix, 15, palette.secondary)
            }
        }
    }
}

@Composable
private fun QuickNotices(endInput: () -> Unit) {
    val s = app
    val b = s.current
    if (s.demo) {
        Panel {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Label("示例账本", 16, palette.orange, medium)
                TextAction("退出体验") {
                    endInput()
                    s.demoMode(false)
                }
            }
        }
    } else if (s.legacyLink == null && s.connection == null && s.previousNotion.found) {
        Panel {
            Line("恢复旧版 Notion 配置", icon = Symbol.Cloud) {
                endInput()
                s.host.open("connect/legacy", "旧库检查", true)
            }
        }
    } else if (b.legacy.isNotEmpty()) {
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
        Gap(10)
        Panel {
            Line("核对到账", "$due 笔", icon = Symbol.Clock, accent = palette.green) {
                endInput()
                s.host.open(Pages.PLANS, "计划", false)
            }
        }
    }
}
