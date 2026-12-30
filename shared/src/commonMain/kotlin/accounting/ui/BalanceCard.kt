package accounting.ui

import accounting.model.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp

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
    val ink = palette.text
    val sub = palette.secondary
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(palette.paper)) {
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
            Box(Modifier.fillMaxWidth()) {
                Figure(net, 38, ink, bold)
            }
            Gap(if (largeText) 22 else 16)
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
fun TotalsCard(totals: Totals, title: String = "本月结余", showExclusions: Boolean = true) {
    val code = app.current.settings.base
    val partial = totals.missing > 0
    BalanceCard(
        if (partial) "已折算结余" else title,
        code,
        Money.text(totals.net, code),
        "收入" to Money.text(totals.income, code),
        "支出" to Money.text(totals.expense, code),
    )
    if (partial && showExclusions) Hint("还有 ${totals.missing} 笔缺少汇率，暂未计入以上金额。", palette.orange)
}
