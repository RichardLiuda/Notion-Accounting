package com.RichardLiu.notionaccounting

import accounting.model.Money
import accounting.ui.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*

private enum class TileChoice(val title: String) {
    CATEGORY("分类"),
    ACCOUNT("账户"),
}

/**
 * Keep the fallback in the same system window, including its pickers. A second platform dialog
 * would need an Activity token, which a TileService does not own.
 */
@Composable
internal fun ComposeTile(session: LedgerSession, entry: TileEntry) {
    var choice by remember(session.quick) { mutableStateOf<TileChoice?>(null) }
    BackHandler(choice != null) { choice = null }
    val focus = LocalFocusManager.current
    var editNote by remember(session.quick) { mutableStateOf(false) }
    fun leaveNote() {
        if (editNote) {
            focus.clearFocus()
            editNote = false
        }
    }
    val book = session.book
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(32.dp)).background(palette.canvas)) {
        Column(
            Modifier.fillMaxSize()
                .padding(horizontal = 14.dp)
                .padding(top = 8.dp, bottom = 14.dp)
                .then(if (choice == null) Modifier else Modifier.clearAndSetSemantics {}),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 52.dp),
                contentAlignment = Alignment.Center,
            ) {
                Label(
                    entry.title,
                    17,
                    weight = semi,
                    modifier = Modifier.padding(horizontal = 46.dp),
                    align = TextAlign.Center,
                )
                Box(
                    Modifier.align(Alignment.CenterEnd)
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(palette.paper)
                        .clickable(
                            enabled = !session.saving,
                            role = Role.Button,
                            onClick = entry.dismiss,
                        )
                        .semantics { contentDescription = "关闭" },
                    contentAlignment = Alignment.Center,
                ) {
                    IconLine(Symbol.Close)
                }
            }
            if (book == null) {
                Spacer(Modifier.weight(1f))
                if (session.failure) {
                    Label("无法打开账本，原文件已保留。", color = palette.secondary)
                    TextAction("重试") { session.load() }
                } else Label("正在打开本地账本", color = palette.secondary)
                Spacer(Modifier.weight(1f))
                return@Column
            }
            val form = entry.form
            val accounts = book.activeAccounts
            val code = form.account.currency
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Segment(listOf("收入", "支出"), if (form.expense) 1 else 0) {
                    leaveNote()
                    if (!session.saving) form.expense = it == 1
                }
                Spacer(Modifier.height(8.dp))
                val caption = if (accounts.size == 1) form.account.name else "金额"
                Label("$caption · $code", 15, palette.secondary, medium, lines = 1)
                BasicText(
                    form.amount.ifEmpty { Money.text(0, code) },
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                    style =
                        TextStyle(
                            color = if (form.amount.isBlank()) palette.secondary else palette.text,
                            fontWeight = semi,
                            textAlign = TextAlign.Center,
                            fontFeatureSettings = "tnum",
                        ),
                    autoSize = TextAutoSize.StepBased(12.sp, 38.sp),
                    maxLines = 1,
                )
                if (entry.amountError.isNotBlank()) Label(entry.amountError, 14, palette.red)
                if (entry.error.isNotBlank()) Label(entry.error, 14, palette.red)
                Spacer(Modifier.height(4.dp))
                Panel {
                    Line("分类", form.category, arrow = false, icon = categorySymbol(form.category)) {
                        leaveNote()
                        if (!session.saving) choice = TileChoice.CATEGORY
                    }
                    Rule()
                    if (accounts.size > 1) {
                        Line("账户", form.account.name, arrow = false) {
                            leaveNote()
                            if (!session.saving) choice = TileChoice.ACCOUNT
                        }
                        Rule()
                    }
                    // On older systems the sole EditText can acquire keyboard focus when
                    // the shade closes. Mount the input only after a deliberate memo tap.
                    if (!editNote)
                        Line("备注", form.note.ifBlank { "选填" }, arrow = false) {
                            if (!session.saving) editNote = true
                        }
                    else {
                        val requester = remember { FocusRequester() }
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Label("备注", 17)
                            Space(12)
                            Field(
                                form.note,
                                "选填",
                                Modifier.weight(1f),
                                label = "备注",
                                align = TextAlign.End,
                                focusRequester = requester,
                            ) {
                                if (!session.saving) form.note = it
                            }
                        }
                        LaunchedEffect(requester) { requester.requestFocus() }
                    }
                }
                Spacer(Modifier.height(10.dp))
                TileKeypad(entry.keys, !session.saving) {
                    leaveNote()
                    entry.press(it)
                }
            }
            Spacer(Modifier.height(10.dp))
            Action(if (session.saving) "保存中" else form.label, enabled = form.ready) {
                leaveNote()
                entry.submit()
            }
        }
        if (book != null && choice != null) {
            val picker = requireNotNull(choice)
            val form = entry.form
            val category = picker == TileChoice.CATEGORY
            val options =
                if (category) form.tags.map { it to it } else book.activeAccounts.choices()
            val selected = if (category) form.category else form.account.id
            Box(
                Modifier.fillMaxSize()
                    .background(Color.Black.copy(alpha = .28f))
                    .clickable { choice = null }
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Panel(Modifier.semantics { paneTitle = picker.title }) {
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(options) { (id, name) ->
                            Line(
                                name,
                                if (selected == id) "✓" else "",
                                arrow = false,
                                valueColor = palette.blue,
                            ) {
                                if (category) form.category = id else form.selectedAccount = id
                                choice = null
                            }
                        }
                    }
                    Rule()
                    Line("取消", arrow = false) { choice = null }
                }
            }
        }
    }
}

@Composable
private fun TileKeypad(keys: List<String>, enabled: Boolean, press: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        keys.chunked(3).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { key ->
                    val number = key.length == 1 && key[0] in '0'..'9'
                    Box(
                        Modifier.weight(1f)
                            .heightIn(min = 46.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(if (number) palette.paper else Color.Transparent)
                            .clickable(enabled = enabled, role = Role.Button) { press(key) }
                            .semantics { if (key == "退格") contentDescription = key },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (key == "退格") IconLine(Symbol.Backspace, size = 24)
                        else
                            Label(key, if (key == "清空") 16 else 24, weight = medium, numeric = true)
                    }
                }
            }
        }
    }
}
