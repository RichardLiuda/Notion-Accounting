package accounting.ui

import accounting.model.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.*

@Immutable
class Paints(val dark: Boolean) {
    val canvas = Color(if (dark) 0xff000000 else 0xfff2f2f7)
    val paper = Color(if (dark) 0xff1c1c1e else 0xffffffff)
    val inset = Color(if (dark) 0xff2c2c2e else 0xffe9e9ed)
    val text = Color(if (dark) 0xffffffff else 0xff101012)
    val secondary = Color(if (dark) 0xffaaaab0 else 0xff68686f)
    val divider = Color(if (dark) 0xff38383a else 0xffdedee2)
    val blue = Color(if (dark) 0xff58aaff else 0xff0068dc)
    val green = Color(if (dark) 0xff43d5ab else 0xff008367)
    val red = Color(if (dark) 0xffff7779 else 0xffce3e47)
    val orange = Color(if (dark) 0xffffbf5a else 0xffb9650a)
    val violet = Color(if (dark) 0xffba9bff else 0xff7851ca)
}

private val LocalPaints = staticCompositionLocalOf { Paints(false) }
val palette: Paints
    @Composable @ReadOnlyComposable get() = LocalPaints.current
val LocalSession = staticCompositionLocalOf<LedgerSession> { error("应用尚未初始化") }
val app: LedgerSession
    @Composable @ReadOnlyComposable get() = LocalSession.current
val LocalAndroid = staticCompositionLocalOf { false }
val LocalReduced = staticCompositionLocalOf { false }
val largeText: Boolean
    @Composable get() = LocalDensity.current.fontScale > 1.24f
val pageInset = 20.dp
val softShape = RoundedCornerShape(24.dp)
val bold = FontWeight.Bold
val medium = FontWeight.Medium
val semi = FontWeight.SemiBold
val regular = FontWeight.Normal
val white = Color.White
val actionBlue = Color(0xff0071e3)

@Composable
fun LedgerTheme(
    session: LedgerSession,
    android: Boolean,
    reduced: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark =
        when (session.appearance) {
            Appearance.SYSTEM -> isSystemInDarkTheme()
            Appearance.LIGHT -> false
            Appearance.DARK -> true
        }
    val colors = remember(dark) { Paints(dark) }
    val material =
        if (dark)
            darkColorScheme(
                primary = colors.blue,
                surface = colors.paper,
                background = colors.canvas,
            )
        else
            lightColorScheme(
                primary = colors.blue,
                surface = colors.paper,
                background = colors.canvas,
            )
    CompositionLocalProvider(
        LocalSession provides session,
        LocalPaints provides colors,
        LocalAndroid provides android,
        LocalReduced provides reduced,
    ) {
        MaterialTheme(colorScheme = material, content = content)
    }
}

@Composable
fun Label(
    text: String,
    size: Int = 16,
    color: Color = palette.text,
    weight: FontWeight = regular,
    modifier: Modifier = Modifier,
    lines: Int = Int.MAX_VALUE,
    align: TextAlign? = null,
    numeric: Boolean = false,
) {
    Text(
        text,
        modifier,
        color = color,
        fontSize = size.sp,
        fontWeight = weight,
        textAlign = align,
        maxLines = lines,
        overflow = if (lines < Int.MAX_VALUE) TextOverflow.Ellipsis else TextOverflow.Clip,
        style =
            TextStyle(
                fontFeatureSettings = if (numeric) "tnum" else null,
                letterSpacing = if (numeric && size >= 24) (-0.65).sp else 0.sp,
                lineHeight = (size * 1.3f).sp,
                lineHeightStyle =
                    LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
            ),
    )
}

@Composable
fun Figure(
    value: String,
    size: Int = 20,
    color: Color = palette.text,
    weight: FontWeight = semi,
    align: TextAlign = TextAlign.Start,
    maskable: Boolean = true,
) {
    val text = if (maskable && app.mask) "••••••" else value
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale
        val fit =
            (maxWidth.value / ((text.length * 0.57f + 0.6f) * scale))
                .toInt()
                .coerceAtLeast(min(15, size))
        Label(
            text,
            min(size, fit),
            color,
            weight,
            Modifier.fillMaxWidth(),
            align = align,
            numeric = true,
        )
    }
}

@Composable fun Gap(dp: Int = 12) = Spacer(Modifier.height(dp.dp))

@Composable fun Space(dp: Int = 10) = Spacer(Modifier.width(dp.dp))

@Composable
fun Rule(start: Int = 16) =
    Box(
        Modifier.padding(start = start.dp).fillMaxWidth().height(0.6.dp).background(palette.divider)
    )

@Composable
fun Round(
    symbol: Symbol,
    description: String,
    color: Color = palette.blue,
    bg: Color = Color.Transparent,
    size: Int = 22,
    diameter: Int = 38,
    enabled: Boolean = true,
    onTap: () -> Unit,
) {
    Box(
        Modifier.size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onTap)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(diameter.dp).background(bg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            IconLine(symbol, color, size, if (symbol == Symbol.Plus) 2.3f else 1.95f)
        }
    }
}

@Composable
fun Badge(symbol: Symbol, color: Color, size: Int = 40) {
    Box(
        Modifier.size(size.dp)
            .background(
                color.copy(alpha = if (palette.dark) 0.22f else 0.105f),
                RoundedCornerShape((size * .34f).dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        IconLine(symbol, color, (size * .56).roundToInt(), 2f)
    }
}

@Composable
internal fun EntryIcon(symbol: Symbol, warning: Boolean = false) {
    val ink = if (warning) palette.orange else palette.secondary
    Box(
        Modifier.size(30.dp)
            .background(ink.copy(alpha = if (palette.dark) .17f else .09f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        IconLine(symbol, ink, 19, 2f)
    }
}

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(softShape).background(palette.paper), content = content)
}

@Composable
fun Action(
    text: String,
    secondary: Boolean = false,
    danger: Boolean = false,
    icon: Symbol? = null,
    enabled: Boolean = true,
    onTap: () -> Unit,
) {
    val color = if (danger) palette.red else palette.blue
    val fg = if (!enabled) palette.secondary else if (secondary) color else white
    val bg =
        when {
            !enabled -> palette.inset
            secondary -> color.copy(alpha = 0.11f)
            danger -> Color(0xffdc3446)
            else -> actionBlue
        }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 51.dp)
            .clip(CircleShape)
            .background(bg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onTap)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            IconLine(icon, fg, 20, 2.25f)
            Space(6)
        }
        Label(text, 17, fg, semi, align = TextAlign.Center)
    }
}

@Composable
fun TextAction(
    text: String,
    color: Color = palette.blue,
    enabled: Boolean = true,
    onTap: () -> Unit,
) {
    Box(
        Modifier.defaultMinSize(48.dp, 48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onTap)
            .padding(6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(
            text,
            16,
            color.copy(alpha = if (enabled) 1f else .45f),
            medium,
            align = TextAlign.Center,
        )
    }
}

@Composable
fun Line(
    title: String,
    value: String = "",
    detail: String = "",
    icon: Symbol? = null,
    accent: Color = palette.blue,
    valueColor: Color = palette.secondary,
    destructive: Boolean = false,
    arrow: Boolean = true,
    expanded: Boolean? = null,
    entryIcon: Boolean = false,
    onTap: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .then(
                if (onTap != null) Modifier.clickable(role = Role.Button, onClick = onTap)
                else Modifier
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            if (entryIcon) EntryIcon(icon)
            else
                Box(
                    Modifier.size(30.dp).background(accent, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    IconLine(icon, if (accent.luminance() > .47f) Color.Black else white, 18, 2f)
                }
            Space(12)
        }
        Column(Modifier.weight(1f)) {
            Label(title, 17, if (destructive) palette.red else palette.text)
            if (detail.isNotBlank()) {
                Gap(4)
                Label(detail, 13, palette.secondary)
            }
            if (largeText && value.isNotBlank()) {
                Gap(3)
                Label(value, 15, valueColor)
            }
        }
        if (!largeText && value.isNotBlank()) {
            Space(6)
            Label(
                value,
                16,
                valueColor,
                regular,
                Modifier.widthIn(max = 160.dp),
                align = TextAlign.End,
            )
        }
        if (onTap != null && arrow) {
            Space(7)
            val angle by
                animateFloatAsState(
                    targetValue = if (expanded == true) 180f else 0f,
                    animationSpec = if (LocalReduced.current) snap() else tween(180),
                    label = "展开选项",
                )
            Box(Modifier.rotate(angle)) {
                IconLine(
                    if (expanded == null) Symbol.Right else Symbol.Expand,
                    palette.secondary.copy(alpha = .58f),
                    16,
                    2.5f,
                )
            }
        }
    }
}

@Composable
fun SwitchLine(title: String, checked: Boolean, detail: String = "", onChange: (Boolean) -> Unit) {
    var drag by remember(checked) { mutableStateOf<Float?>(null) }
    val update by rememberUpdatedState(onChange)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val position by
        animateFloatAsState(
            targetValue = drag ?: if (checked) 1f else 0f,
            animationSpec =
                if (LocalReduced.current || drag != null) snap()
                else spring(dampingRatio = .85f, stiffness = 740f),
            label = "开关状态",
        )
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 9.dp)
            .semantics(mergeDescendants = true) {
                stateDescription = if (checked) "已开启" else "已关闭"
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Label(title, 17)
            if (detail.isNotBlank()) {
                Gap(3)
                Label(detail, 13, palette.secondary)
            }
        }
        Space()
        val progress = (drag ?: position).coerceIn(0f, 1f)
        Box(
            Modifier.width(58.dp)
                .height(32.dp)
                .pointerInput(checked, rtl) {
                    detectHorizontalDragGestures(
                        onDragCancel = { drag = null },
                        onDragEnd = {
                            val next = drag?.let { it > .5f }
                            drag = null
                            if (next != null && next != checked) update(next)
                        },
                    ) { change, _ ->
                        change.consume()
                        val x = change.position.x / size.width
                        drag = (((if (rtl) 1f - x else x) - .3f) / .4f).coerceIn(0f, 1f)
                    }
                }
                .background(lerp(palette.divider, Color(0xff34c759), progress), CircleShape)
                .padding(3.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier.offset(x = 20.dp * progress)
                    .width(32.dp)
                    .height(26.dp)
                    .shadow(2.dp, CircleShape)
                    .background(white, CircleShape)
            )
        }
    }
}

@Composable
fun Section(title: String, action: String? = null, onTap: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(title, 17, weight = semi, modifier = Modifier.weight(1f).semantics { heading() })
        if (action != null) TextAction(action, onTap = onTap)
    }
}

@Composable
fun Hint(text: String, color: Color = palette.secondary) {
    Label(
        text,
        13,
        color,
        regular,
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/**
 * Shared by the compatibility tab bar and in-page controls. Dragging only previews a position.
 * Committing once on release prevents accidental route changes or discarded drafts.
 */
@Composable
fun SelectionTrack(
    count: Int,
    selected: Int,
    tint: Color,
    modifier: Modifier = Modifier,
    raised: Boolean = false,
    onSelect: (Int) -> Unit,
    cells: @Composable RowScope.(preview: Int) -> Unit,
) {
    if (count < 1) return
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val reduced = LocalReduced.current
    var drag by remember(count, selected) { mutableStateOf<Float?>(null) }
    val choose by rememberUpdatedState(onSelect)
    val position by
        animateFloatAsState(
            targetValue = drag ?: selected.toFloat(),
            animationSpec =
                if (reduced || drag != null) snap()
                else spring(dampingRatio = .88f, stiffness = 660f),
            label = "选择位置",
        )
    Box(
        modifier.fillMaxWidth().selectableGroup().pointerInput(count, selected, rtl) {
            fun preview(x: Float, y: Float): Float? {
                val margin = 36.dp.toPx()
                if (y < -margin || y > size.height + margin) return null
                val point = if (rtl) size.width - x else x
                return (point / size.width.coerceAtLeast(1) * count - .5f).coerceIn(0f, count - 1f)
            }
            detectHorizontalDragGestures(
                onDragStart = { drag = preview(it.x, it.y) },
                onDragCancel = { drag = null },
                onDragEnd = {
                    val next = drag?.roundToInt()
                    drag = null
                    if (next != null && next != selected) choose(next)
                },
            ) { change, _ ->
                change.consume()
                drag = preview(change.position.x, change.position.y)
            }
        }
    ) {
        Box(Modifier.matchParentSize()) {
            Box(
                Modifier.fillMaxWidth(1f / count)
                    .fillMaxHeight()
                    .graphicsLayer {
                        translationX = size.width * (drag ?: position) * if (rtl) -1f else 1f
                    }
                    .then(if (raised) Modifier.shadow(2.dp, CircleShape) else Modifier)
                    .background(tint, CircleShape)
            )
        }
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            cells(drag?.roundToInt() ?: selected)
        }
    }
}

@Composable
fun Segment(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SelectionTrack(
        count = labels.size,
        selected = selected,
        tint = if (palette.dark) Color(0xff636366) else white,
        modifier =
            Modifier.clip(CircleShape)
                .background(if (palette.dark) Color(0xff363638) else Color(0xffe3e3e8))
                .padding(3.dp),
        raised = true,
        onSelect = onSelect,
    ) { preview ->
        labels.forEachIndexed { i, title ->
            Box(
                Modifier.weight(1f)
                    .heightIn(min = 38.dp)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .selectable(selected == i, role = Role.Tab) { onSelect(i) }
                    .padding(horizontal = 3.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Label(
                    title,
                    15,
                    weight = if (preview == i) semi else regular,
                    align = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
fun Empty(
    symbol: Symbol,
    title: String,
    subtitle: String,
    action: String? = null,
    onTap: () -> Unit = {},
) {
    Panel {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Badge(symbol, palette.blue, 52)
            Gap(14)
            Label(title, 19, weight = semi, align = TextAlign.Center)
            Gap(6)
            Label(subtitle, 15, palette.secondary, align = TextAlign.Center)
            if (action != null) {
                Gap(12)
                TextAction(action, onTap = onTap)
            }
        }
    }
}

/** Only the outer corners are rounded. Rows remain lazy even for years of history. */
internal fun <T> LazyListScope.groupedRows(
    values: List<T>,
    key: (T) -> Any,
    indent: Int = 58,
    androidIndent: Int = indent,
    content: @Composable (T) -> Unit,
) {
    itemsIndexed(values, key = { _, item -> key(item) }) { index, item ->
        val top = if (index == 0) 24.dp else 0.dp
        val bottom = if (index == values.lastIndex) 24.dp else 0.dp
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(top, top, bottom, bottom))
                .background(palette.paper)
        ) {
            content(item)
            if (index != values.lastIndex) Rule(if (LocalAndroid.current) androidIndent else indent)
        }
    }
}

@Composable
fun ScreenList(root: Boolean = false, body: LazyListScope.() -> Unit) {
    val bottom =
        when {
            root -> 116
            !LocalAndroid.current -> 108
            else -> 32
        }
    Box(Modifier.fillMaxSize().background(palette.canvas), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 700.dp).fillMaxSize(),
            contentPadding =
                PaddingValues(
                    start = pageInset,
                    end = pageInset,
                    top = 8.dp,
                    bottom = bottom.dp,
                ),
            content = body,
        )
    }
}

@Composable
fun Confirm(
    title: String,
    description: String,
    action: String,
    destructive: Boolean = false,
    cancel: () -> Unit,
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = cancel,
        containerColor = palette.paper,
        shape = RoundedCornerShape(26.dp),
        title = { Label(title, 20, weight = semi) },
        text = { Label(description, 16, palette.secondary) },
        confirmButton = {
            TextAction(action, if (destructive) palette.red else palette.blue, onTap = confirm)
        },
        dismissButton = { TextAction("取消", onTap = cancel) },
    )
}
