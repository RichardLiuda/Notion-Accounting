package accounting.ui

import accounting.model.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlin.math.*

@Immutable
class Paints(val dark: Boolean) {
    val canvas = Color(if (dark) 0xff0c0d10 else 0xfff3f4f8)
    val paper = Color(if (dark) 0xff1c1d22 else 0xffffffff)
    val inset = Color(if (dark) 0xff2c2d33 else 0xffebedf3)
    val text = Color(if (dark) 0xfff5f6fa else 0xff171b24)
    val secondary = Color(if (dark) 0xffa8acb6 else 0xff666d7b)
    val divider = Color(if (dark) 0xff393941 else 0xffe5e7ed)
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
val softShape = RoundedCornerShape(21.dp)
val bold = FontWeight.Bold
val medium = FontWeight.Medium
val semi = FontWeight.SemiBold
val regular = FontWeight.Normal
val white = Color.White
val actionBlue = Color(0xff0875ef)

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
    onTap: () -> Unit,
) {
    Box(
        Modifier.size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onTap)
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
    val fg = if (secondary) color else white
    val bg =
        if (secondary) color.copy(alpha = 0.11f) else if (danger) Color(0xffdc3446) else actionBlue
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 51.dp)
            .alpha(if (enabled) 1f else .45f)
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
    onTap: (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 55.dp)
            .then(
                if (onTap != null) Modifier.clickable(role = Role.Button, onClick = onTap)
                else Modifier
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Badge(icon, accent, 32)
            Space(12)
        }
        Column(Modifier.weight(1f)) {
            Label(title, 16, if (destructive) palette.red else palette.text, medium)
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
                15,
                valueColor,
                regular,
                Modifier.widthIn(max = 160.dp),
                align = TextAlign.End,
            )
        }
        if (onTap != null && arrow) {
            Space(7)
            IconLine(Symbol.Right, palette.secondary.copy(alpha = .68f), 16, 2.35f)
        }
    }
}

@Composable
fun SwitchLine(title: String, checked: Boolean, detail: String = "", onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 55.dp)
            .clickable(role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .semantics(mergeDescendants = true) {
                stateDescription = if (checked) "已开启" else "已关闭"
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Label(title, 16, weight = medium)
            if (detail.isNotBlank()) {
                Gap(4)
                Label(detail, 13, palette.secondary)
            }
        }
        Space()
        Box(
            Modifier.width(49.dp)
                .height(30.dp)
                .background(if (checked) Color(0xff31bc63) else palette.inset, CircleShape)
                .padding(2.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.size(26.dp).shadow(2.dp, CircleShape).background(white, CircleShape))
        }
    }
}

@Composable
fun Section(title: String, action: String? = null, onTap: () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Label(title, 19, weight = bold, modifier = Modifier.weight(1f).semantics { heading() })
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
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
    )
}

@Composable
fun Segment(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    var drag by remember { mutableStateOf<Int?>(null) }
    val choose by rememberUpdatedState(onSelect)
    Row(
        Modifier.fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(16.dp))
            .background(if (palette.dark) Color(0xff34363c) else Color(0xffe3e5ec))
            .padding(3.dp)
            .pointerInput(labels.size) {
                fun position(x: Float) =
                    floor(x * labels.size / size.width).toInt().coerceIn(labels.indices)
                detectHorizontalDragGestures(
                    onDragStart = { drag = position(it.x) },
                    onDragCancel = { drag = null },
                    onDragEnd = {
                        drag?.let { choose(it) }
                        drag = null
                    },
                ) { change, _ ->
                    drag = position(change.position.x)
                }
            }
    ) {
        labels.forEachIndexed { i, title ->
            val chosen = i == (drag ?: selected)
            val shape = RoundedCornerShape(13.dp)
            Box(
                Modifier.weight(1f)
                    .heightIn(min = 42.dp)
                    .fillMaxHeight()
                    .then(
                        if (chosen)
                            Modifier.shadow(2.dp, shape)
                                .background(if (palette.dark) Color(0xff555860) else white, shape)
                        else Modifier
                    )
                    .clip(shape)
                    .clickable(role = Role.Tab) { onSelect(i) }
                    .semantics { this.selected = selected == i }
                    .padding(horizontal = 2.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                Label(title, 15, weight = if (chosen) semi else regular, align = TextAlign.Center)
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
                    start = 16.dp,
                    end = 16.dp,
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
