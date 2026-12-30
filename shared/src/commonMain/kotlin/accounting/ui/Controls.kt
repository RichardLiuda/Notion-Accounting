package accounting.ui

import accounting.model.*
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.*
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.datetime.*

@Stable
class Form(
    val route: String,
    val initial: Map<String, String>,
    private val session: LedgerSession,
) {
    private val values =
        mutableStateMapOf<String, String>().apply {
            putAll(initial + session.drafts[route].orEmpty())
        }
    val dirty
        get() = initial.size != values.size || initial.any { (key, value) -> values[key] != value }

    operator fun get(key: String) = values[key].orEmpty()

    operator fun set(key: String, value: String) {
        values[key] = value
        if (dirty) session.drafts[route] = values.toMap() else discard()
    }

    fun discard() {
        session.drafts.remove(route)
    }

    fun flag(key: String) = get(key) == "true"

    fun amount(key: String, code: String, zero: Boolean = false): Long {
        val text = get(key)
        val number = if (text.isBlank() && zero) 0L else Money.parse(text, code)
        require(number != null && (zero || number > 0)) {
            "请检查 $code 金额，最多 ${Money.digits(code)} 位小数"
        }
        return number
    }
}

@Composable
fun form(route: String, init: () -> Map<String, String>): Form {
    val session = app
    return remember(route) { Form(route, init(), session) }
}

@Composable
fun Editor(
    title: String,
    fields: Form? = null,
    action: String = "保存",
    enabled: Boolean = true,
    commit: (() -> Unit)? = null,
    footer: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val session = app
    val focus = LocalFocusManager.current
    var prompt by remember { mutableStateOf(false) }
    val back = LocalEditorBack.current
    // Keep the title centered and long Android verbs above the keyboard at every text size.
    val docked = LocalAndroid.current && commit != null && footer == null
    val active = enabled && !session.saving
    val submit: () -> Unit = {
        if (!session.saving && enabled) {
            try {
                commit?.invoke()
            } catch (e: IllegalArgumentException) {
                session.notifyUser(e.message ?: "请检查填写内容")
            }
        }
    }
    fun close() {
        if (!session.saving) {
            focus.clearFocus()
            if (back != null) back.leave()
            else if (fields?.dirty == true) prompt = true else session.host.close()
        }
    }
    // Pickers below register after this guard, so Back collapses them before asking about drafts.
    if (LocalAndroid.current && fields != null) {
        LocalSheetBack.current(back == null && fields.dirty && !prompt) { close() }
    }
    Column(Modifier.fillMaxSize().background(palette.canvas).imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                Round(
                    if (back != null) Symbol.Left else Symbol.Close,
                    back?.label ?: if (commit != null) "取消" else "关闭",
                    palette.text,
                    palette.paper,
                    diameter = 44,
                    enabled = !session.saving,
                    onTap = ::close,
                )
            }
            Label(
                title,
                17,
                weight = semi,
                align = TextAlign.Center,
                modifier = Modifier.weight(1.7f).semantics { heading() },
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (commit != null && !docked) {
                    if (action == "保存" || action == "确认" || action == "完成") {
                        Round(
                            Symbol.Check,
                            if (session.saving) "保存中" else action,
                            if (active) white else palette.secondary,
                            if (active) actionBlue else palette.inset,
                            diameter = 44,
                            enabled = active,
                            onTap = submit,
                        )
                    } else {
                        TextAction(
                            if (session.saving) "保存中" else action,
                            enabled = active,
                            onTap = submit,
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 680.dp)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = pageInset)
                    .padding(top = 10.dp, bottom = 42.dp),
                content = body,
            )
        }
        footer?.invoke()
        if (docked) {
            Box(Modifier.fillMaxWidth().padding(horizontal = pageInset, vertical = 10.dp)) {
                Action(if (session.saving) "保存中" else action, enabled = active, onTap = submit)
            }
        }
        if (!LocalAndroid.current && WindowInsets.ime.getBottom(LocalDensity.current) > 0) {
            Row(
                Modifier.fillMaxWidth().background(palette.paper).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextAction("收起键盘") { focus.clearFocus() }
            }
        }
    }
    if (prompt && fields != null) {
        AlertDialog(
            onDismissRequest = { prompt = false },
            containerColor = palette.paper,
            shape = RoundedCornerShape(26.dp),
            title = { Label("保留这次输入？", 20, weight = semi) },
            text = { Label("保留后，本次使用期间再次打开此表单可以继续填写。", 15, palette.secondary) },
            confirmButton = {
                TextAction("保留草稿") {
                    prompt = false
                    session.host.close()
                }
            },
            dismissButton = {
                Row {
                    TextAction(if (LocalAndroid.current) "放弃草稿" else "放弃", palette.red) {
                        prompt = false
                        fields.discard()
                        session.host.close()
                    }
                    TextAction("继续编辑") { prompt = false }
                }
            },
        )
    }
}

@Composable
fun Field(
    value: String,
    hint: String,
    modifier: Modifier = Modifier,
    decimal: Boolean = false,
    secure: Boolean = false,
    focus: Boolean = false,
    size: Int = 16,
    label: String = hint,
    align: TextAlign = TextAlign.Start,
    limit: Int = 800,
    focusRequester: FocusRequester? = null,
    changed: (String) -> Unit,
) {
    val requester = focusRequester ?: remember { FocusRequester() }
    val number =
        if (decimal) KeyboardType.Decimal
        else if (secure) KeyboardType.Password else KeyboardType.Text
    val color = palette.text
    val focusManager = LocalFocusManager.current
    BasicTextField(
        value = value,
        onValueChange = { input ->
            if (input.length <= limit && (!decimal || input.all { it in "0123456789.,-。．" }))
                changed(input)
        },
        modifier = modifier.focusRequester(requester).semantics { contentDescription = label },
        singleLine = true,
        cursorBrush = SolidColor(palette.blue),
        visualTransformation =
            if (secure) PasswordVisualTransformation() else VisualTransformation.None,
        textStyle =
            TextStyle(
                color = color,
                fontSize = size.sp,
                fontWeight = if (size > 23) semi else regular,
                textAlign = align,
                fontFeatureSettings = if (decimal) "tnum" else null,
            ),
        keyboardOptions =
            KeyboardOptions(
                keyboardType = number,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false,
            ),
        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                contentAlignment =
                    when (align) {
                        TextAlign.End -> Alignment.CenterEnd
                        TextAlign.Center -> Alignment.Center
                        else -> Alignment.CenterStart
                    },
            ) {
                if (value.isEmpty())
                    Label(
                        hint,
                        size,
                        if (size > 23) palette.secondary else palette.secondary.copy(.78f),
                        if (size > 23) semi else regular,
                        align = align,
                    )
                inner()
            }
        },
    )
    if (focus)
        LaunchedEffect(Unit) {
            delay(365)
            requester.requestFocus()
        }
}

@Composable
fun Input(
    title: String,
    value: String,
    hint: String,
    number: Boolean = false,
    secure: Boolean = false,
    change: (String) -> Unit,
) {
    if (largeText || secure || title.length >= 7) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Label(title, 15, palette.secondary, medium)
            Field(
                value,
                hint,
                Modifier.fillMaxWidth(),
                decimal = number,
                secure = secure,
                label = title,
                changed = change,
            )
        }
    } else
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(title, 17)
            Space(12)
            Field(
                value,
                hint,
                Modifier.weight(1f),
                decimal = number,
                align = TextAlign.End,
                label = title,
                changed = change,
            )
        }
}

@Composable
fun AmountInput(
    f: Form,
    code: String,
    key: String = "amount",
    label: String = "金额",
    auto: Boolean = true,
) {
    Panel {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Label(code, 20, palette.blue, semi)
            Space(16)
            Field(
                f[key],
                Money.text(0L, code),
                Modifier.weight(1f),
                decimal = true,
                focus = auto,
                size = if (f[key].length > 11) 24 else 35,
                label = label,
                limit = 22,
            ) {
                f[key] = it
            }
            if (f[key].isNotEmpty())
                Round(Symbol.Close, "清空$label", palette.secondary, size = 17, diameter = 28) {
                    f[key] = ""
                }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Chips(labels: List<String>, selected: String, onTap: (String) -> Unit) {
    val ink = palette.blue
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEach { value ->
            val active = value == selected
            Box(
                Modifier.heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.RadioButton) { onTap(value) }
                    .semantics { this.selected = active },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.background(
                            if (active) ink.copy(alpha = .14f) else palette.inset,
                            RoundedCornerShape(13.dp),
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Label(
                        value,
                        15,
                        if (active) ink else palette.text,
                        if (active) semi else regular,
                    )
                }
            }
        }
    }
}

@Composable
fun Picker(
    title: String,
    value: String,
    options: List<Pair<String, String>>,
    optional: String? = null,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val keyboard = LocalFocusManager.current
    val current =
        options.firstOrNull { it.first == value }?.second ?: optional ?: value.ifBlank { "请选择" }
    Line(title, current, expanded = open) {
        keyboard.clearFocus()
        open = !open
        query = ""
    }
    LocalSheetBack.current(open) { open = false }
    ExpandingChoices(open) {
        Column(
            Modifier.fillMaxWidth()
                .background(palette.inset.copy(.45f))
                .padding(horizontal = 12.dp, vertical = 6.dp)
        ) {
            if (options.size > 12)
                Field(query, "搜索", Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                    query = it
                }
            val list = if (optional != null) listOf("" to optional) + options else options
            val filtered = list.filter { it.second.contains(query.trim(), true) }
            LazyColumn(Modifier.heightIn(max = 272.dp)) {
                items(filtered) { (id, label) ->
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(value == id, role = Role.RadioButton) {
                                keyboard.clearFocus()
                                onPick(id)
                                open = false
                            }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Label(
                            label,
                            16,
                            if (value == id) palette.blue else palette.text,
                            modifier = Modifier.weight(1f),
                        )
                        if (value == id) IconLine(Symbol.Check, palette.blue, 20, 2.5f)
                    }
                }
                if (filtered.isEmpty()) item { Hint("没有匹配项") }
            }
        }
    }
}

fun List<Account>.choices() = map { it.id to it.label }

@Composable
private fun ExpandingChoices(open: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = open,
        enter = expandVertically(tween(265), expandFrom = Alignment.Top) + fadeIn(tween(175)),
        exit = shrinkVertically(tween(220), shrinkTowards = Alignment.Top) + fadeOut(tween(150)),
    ) {
        content()
    }
}

fun List<String>.options() = map { it to it }

val codes = Money.currencies.options()

@Composable
fun DateLine(title: String, value: String, optional: String? = null, change: (String) -> Unit) {
    val session = app
    var open by remember { mutableStateOf(false) }
    val selected = value.takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) }
    var month by remember(value) { mutableStateOf((selected ?: session.day).monthStart()) }
    val focus = LocalFocusManager.current
    Line(
        title,
        if (selected == null) optional ?: "选择日期" else "${selected.year}年${selected.chineseDay()}",
        valueColor = palette.blue,
    ) {
        focus.clearFocus()
        open = !open
    }
    LocalSheetBack.current(open) { open = false }
    ExpandingChoices(open) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Round(Symbol.Left, "上一月") {
                    if (month.year > 1900 || month.month.number > 1) month = month.monthShift(-1)
                }
                Label(
                    "${month.year}年${month.month.number}月",
                    16,
                    weight = semi,
                    modifier = Modifier.weight(1f),
                    align = TextAlign.Center,
                )
                Round(Symbol.Right, "下一月") {
                    if (month.year < 2200 || month.month.number < 12) month = month.monthShift(1)
                }
            }
            AnimatedContent(
                targetState = month,
                label = "calendar month",
                transitionSpec = {
                    val direction = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(230)) { it * direction } +
                        fadeIn(tween(190))) togetherWith
                        (slideOutHorizontally(tween(230)) { -it * direction } + fadeOut(tween(175)))
                },
            ) { visibleMonth ->
                Column {
                    CalendarGrid(visibleMonth, selected) {
                        if (open && visibleMonth == month) {
                            change(it.toString())
                            open = false
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                TextAction("前一年", enabled = month.year > 1900) { month = month.monthShift(-12) }
                if (optional != null)
                    TextAction(optional) {
                        change("")
                        open = false
                    }
                TextAction("今天") {
                    change(session.day.toString())
                    open = false
                }
                TextAction("后一年", enabled = month.year < 2200) { month = month.monthShift(12) }
            }
        }
    }
}

@Composable
fun CalendarGrid(
    month: LocalDate,
    selected: LocalDate?,
    entries: Map<LocalDate, List<Entry>> = emptyMap(),
    pick: (LocalDate) -> Unit,
) {
    val s = app
    val monday = s.current.settings.weekStartsMonday
    val start = month.monthStart().weekStart(monday)
    val last = month.monthEnd()
    val days = if (monday) "一二三四五六日" else "日一二三四五六"
    Row(Modifier.fillMaxWidth()) {
        days.forEach {
            Label(
                it.toString(),
                13,
                palette.secondary,
                medium,
                Modifier.weight(1f),
                align = TextAlign.Center,
            )
        }
    }
    Gap(5)
    for (week in 0..5) {
        if (start.shift(week * 7) > last) break
        Row(Modifier.fillMaxWidth()) {
            for (i in 0..6) {
                val day = start.shift(week * 7 + i)
                val active = selected == day
                val rows = entries[day].orEmpty()
                Box(
                    Modifier.weight(1f).heightIn(min = 44.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (day.month == month.month) {
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) actionBlue else Color.Transparent)
                                .clickable(role = Role.Button) { pick(day) }
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "${day.chineseDay()}，${rows.size} 笔"
                                }
                                .padding(vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Label(
                                day.day.toString(),
                                15,
                                if (active) white
                                else if (day == s.day) palette.blue else palette.text,
                                if (active || day == s.day) bold else regular,
                            )
                            Gap(4)
                            Row(
                                Modifier.height(5.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                if (rows.any { it.incoming })
                                    Box(
                                        Modifier.size(5.dp)
                                            .background(
                                                if (active) white else palette.green,
                                                CircleShape,
                                            )
                                    )
                                if (rows.any { !it.incoming })
                                    Box(
                                        Modifier.size(5.dp)
                                            .background(
                                                if (active) white else palette.red,
                                                CircleShape,
                                            )
                                    )
                            }
                        }
                    }
                }
            }
        }
    }
}
