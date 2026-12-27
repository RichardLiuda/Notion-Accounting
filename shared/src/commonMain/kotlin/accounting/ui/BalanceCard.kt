package accounting.ui

import accounting.model.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

/**
 * A landscape drawn in the card's own coordinate space. Numbers retain an uncluttered foreground.
 */
@Composable
private fun Lake(modifier: Modifier) {
    val night = palette.dark
    Canvas(modifier.clearAndSetSemantics {}) {
        val w = size.width
        val h = size.height
        val sky =
            if (night) listOf(Color(0xff122641), Color(0xff1a3a5a), Color(0xff193450))
            else listOf(Color(0xffdceeff), Color(0xffd3ebff), Color(0xffc5e0fc))
        drawRect(Brush.linearGradient(sky, Offset.Zero, Offset(w, h)))
        val s = minOf(w / 350f, h / 193f)
        translate(w - 350 * s, h * .54f - 103 * s) {
            scale(s, s, Offset.Zero) {
                val sun = if (night) Color(0xfffff1cf) else Color(0xffffd37d)
                drawCircle(
                    Brush.radialGradient(
                        listOf(sun.copy(alpha = .28f), Color.Transparent),
                        Offset(284f, 48f),
                        58f,
                    ),
                    58f,
                    Offset(284f, 48f),
                )
                drawCircle(sun, 18.5f, Offset(284f, 48f))
                if (night) drawCircle(Color(0xff1a3a5a), 17f, Offset(278f, 42f))
                fun ridge(color: Color, block: Path.() -> Unit) {
                    val path = Path()
                    path.moveTo(100f, 109f)
                    path.block()
                    path.lineTo(355f, 109f)
                    path.close()
                    drawPath(path, color)
                }
                ridge(if (night) Color(0xff28496c) else Color(0xffb0d4f4)) {
                    cubicTo(178f, 97f, 187f, 59f, 225f, 69f)
                    cubicTo(250f, 77f, 278f, 92f, 301f, 62f)
                    cubicTo(314f, 48f, 326f, 49f, 355f, 36f)
                }
                ridge(if (night) Color(0xff32628a) else Color(0xff8cbde8)) {
                    cubicTo(173f, 101f, 184f, 74f, 217f, 86f)
                    cubicTo(275f, 106f, 285f, 64f, 305f, 69f)
                    cubicTo(331f, 73f, 341f, 48f, 355f, 54f)
                }
                ridge(if (night) Color(0xff255075) else Color(0xff619bd6)) {
                    lineTo(223f, 105f)
                    cubicTo(268f, 95f, 285f, 96f, 305f, 84f)
                    cubicTo(327f, 70f, 330f, 82f, 355f, 66f)
                }
                drawRect(
                    Brush.verticalGradient(
                        if (night) listOf(Color(0xff356889), Color(0xff17324e))
                        else listOf(Color(0xff99cef4), Color(0xffcde6fd)),
                        106f,
                        160f,
                    ),
                    Offset(104f, 106f),
                    Size(250f, 75f),
                )
                for (i in 0..8) {
                    val x = 269f + (i * 17 % 13)
                    val y = 108f + i * 2.4f
                    drawLine(
                        sun.copy(alpha = .65f - i * .06f),
                        Offset(x, y),
                        Offset(x + 20 - i, y),
                        1.3f,
                        StrokeCap.Round,
                    )
                }
                fun bird(x: Float, y: Float, r: Float) {
                    val path =
                        Path().apply {
                            moveTo(x - r, y - r * .4f)
                            quadraticTo(x - r * .3f, y - r * .5f, x, y)
                            quadraticTo(x + r * .2f, y - r * .6f, x + r, y - r * .7f)
                        }
                    drawPath(
                        path,
                        if (night) white.copy(.75f) else Color(0xff467aa6),
                        style = Stroke(1.4f, cap = StrokeCap.Round),
                    )
                }
                bird(230f, 41f, 6f)
                bird(246f, 33f, 4f)
                bird(220f, 29f, 3f)
                fun triangle(
                    color: Color,
                    x: Float,
                    y: Float,
                    x2: Float,
                    y2: Float,
                    x3: Float,
                    y3: Float,
                ) {
                    drawPath(
                        Path().apply {
                            moveTo(x, y)
                            lineTo(x2, y2)
                            lineTo(x3, y3)
                            close()
                        },
                        color,
                    )
                }
                drawLine(Color(0xff39577b), Offset(262f, 75f), Offset(262f, 114f), 1.1f)
                triangle(white, 260.9f, 77f, 260.9f, 109.5f, 242f, 109.5f)
                triangle(Color(0xffffefe2), 264f, 86f, 264f, 110f, 275f, 110f)
                drawPath(
                    Path().apply {
                        moveTo(239f, 112f)
                        lineTo(278f, 112f)
                        lineTo(271f, 118f)
                        lineTo(246f, 118f)
                        close()
                    },
                    if (night) Color(0xff95c6ea) else Color(0xff356ba5),
                )
                drawLine(white.copy(alpha = .7f), Offset(231f, 118.5f), Offset(281f, 118.5f), 1.1f)
            }
        }
        drawRect(
            Brush.horizontalGradient(
                listOf(
                    sky.first(),
                    sky.first().copy(.95f),
                    sky.first().copy(.45f),
                    Color.Transparent,
                ),
                0f,
                w * .73f,
            )
        )
        drawRect(
            Brush.verticalGradient(
                listOf(Color.Transparent, sky.first().copy(.93f), sky.first()),
                h * .57f,
                h * .79f,
            )
        )
    }
}

@Composable
fun BalanceCard(
    title: String,
    currency: String,
    net: String,
    left: Pair<String, String>,
    right: Pair<String, String>,
    balance: Boolean = false,
) {
    val session = app
    val ink = if (palette.dark) Color(0xfff0f7ff) else Color(0xff102d4e)
    val sub = if (palette.dark) Color(0xffc2daee) else Color(0xff455f79)
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(27.dp))) {
        Lake(Modifier.matchParentSize())
        Column(
            Modifier.fillMaxWidth().padding(start = 21.dp, end = 20.dp, top = 9.dp, bottom = 19.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("$title · $currency", 15, sub, medium, Modifier.widthIn(max = 205.dp))
                Round(
                    if (session.mask) Symbol.Hide else Symbol.Eye,
                    if (session.mask) "显示金额" else "隐藏金额",
                    sub,
                    size = 18,
                ) {
                    session.toggleMask()
                }
            }
            Box(Modifier.fillMaxWidth(if (net.length > 12 || largeText) .95f else .72f)) {
                Figure(net, 38, ink, bold)
            }
            Gap(if (largeText) 42 else 34)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                @Composable
                fun ColumnScope.Part(label: Pair<String, String>, positive: Boolean) {
                    val color =
                        if (positive) palette.green else if (balance) palette.blue else palette.red
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(18.dp).background(color.copy(alpha = .135f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            IconLine(
                                if (balance) {
                                    if (positive) Symbol.Wallet else Symbol.Clock
                                } else if (positive) Symbol.In else Symbol.Out,
                                color,
                                13,
                                2.5f,
                            )
                        }
                        Space(6)
                        Label(label.first, 14, sub, medium)
                    }
                    Gap(5)
                    Figure(label.second, 21, ink, semi)
                }
                Column(Modifier.weight(1f)) { Part(left, true) }
                Space(10)
                Column(Modifier.weight(1f)) { Part(right, false) }
            }
        }
    }
}

@Composable
fun TotalsCard(totals: Totals, title: String = "本月结余") {
    val code = app.current.settings.base
    val partial = totals.missing > 0
    BalanceCard(
        if (partial) "已折算结余" else title,
        code,
        Money.text(totals.net, code),
        "收入" to Money.text(totals.income, code),
        "支出" to Money.text(totals.expense, code),
    )
    if (partial) Hint("还有 ${totals.missing} 笔缺少汇率，暂未计入以上金额。", palette.orange)
}
