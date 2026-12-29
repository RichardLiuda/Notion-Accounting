package accounting.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

// Small monoline symbols in a common 24-unit optical grid. Platform bars use their native symbols.
enum class Symbol(val path: String) {
    Book(
        "M5 3.5 H19 Q21 3.5 21 5.5 V19 Q21 21 19 21 H5 Q3 21 3 19 V5.5 Q3 3.5 5 3.5 Z M8 3.5 V21 M11.5 8 H17 M11.5 12 H16"
    ),
    Wallet(
        "M4 6 L16 2.8 Q18 2 18 4 V6 M5 6 H19 Q21 6 21 9 V18 Q21 21 18 21 H5 Q2.5 21 2.5 18 V9 Q2.5 6 5 6 M21 11 H16 C12 11 12 16 16 16 H21 M16.5 13.5 H16.7"
    ),
    Calendar(
        "M6 5 H18 Q21 5 21 8 V18 Q21 21 18 21 H6 Q3 21 3 18 V8 Q3 5 6 5 M3 10 H21 M7.5 3 V7 M16.5 3 V7 M8 14 H8.2 M12 14 H12.2 M16 14 H16.2 M8 17.5 H8.2 M12 17.5 H12.2"
    ),
    Chart(
        "M4 21 H20 M5 17 V12 Q5 11 6 11 H7 Q8 11 8 12 V17 M10.5 17 V4 Q10.5 3 11.5 3 H12.5 Q13.5 3 13.5 4 V17 M16 17 V8 Q16 7 17 7 H18 Q19 7 19 8 V17"
    ),
    Gear(
        "M10 2 H14 L14.8 4.5 L17.2 5.7 L19.8 5 L22 9 L20 11 V13 L22 15 L19.8 19 L17.2 18.3 L14.8 19.5 L14 22 H10 L9.2 19.5 L6.8 18.3 L4.2 19 L2 15 L4 13 V11 L2 9 L4.2 5 L6.8 5.7 L9.2 4.5 Z M8.5 12 A3.5 3.5 0 1 0 15.5 12 A3.5 3.5 0 1 0 8.5 12 Z"
    ),
    Plus("M5 12 H19 M12 5 V19"),
    Close("M6 6 L18 18 M6 18 L18 6"),
    Backspace("M9 5 H21 V19 H9 L2 12 Z M12 9 L18 15 M12 15 L18 9"),
    Check("M4 12 L9.5 17.5 L20 6"),
    Right("M9 5 L16 12 L9 19"),
    Left("M15 5 L8 12 L15 19"),
    Expand("M6 9 L12 15 L18 9"),
    Search("M17 10 A7 7 0 1 0 3 10 A7 7 0 1 0 17 10 M15.2 15.2 L21 21"),
    Filter(
        "M3 7 H7 M11 7 H21 M3 17 H13 M17 17 H21 M11 7 A2 2 0 1 0 7 7 A2 2 0 1 0 11 7 M17 17 A2 2 0 1 0 13 17 A2 2 0 1 0 17 17"
    ),
    Eye("M2 12 Q12 -3 22 12 Q12 27 2 12 Z M15 12 A3 3 0 1 0 9 12 A3 3 0 1 0 15 12"),
    Hide("M3 3 L21 21 M5 8 Q3 10 2 12 Q8 21 16 18 M9 5 Q16 3 22 12 L19 16 M9 10 Q8 15 14 15"),
    In("M18 6 L6 18 M6 7 V18 H17"),
    Out("M6 18 L18 6 M18 17 V6 H7"),
    Swap("M3 8 H20 L16 4 M21 16 H4 L8 20"),
    Repeat("M3 11 V9 Q3 6 6 6 H20 L16 2 M21 13 V15 Q21 18 18 18 H4 L8 22"),
    Clock("M21 12 A9 9 0 1 0 3 12 A9 9 0 1 0 21 12 M12 6 V12 L16 14"),
    Bell("M4 17 Q6 14 6 10 C6 1 18 1 18 10 Q18 14 20 17 Z M10 20 Q12 23 14 20 M12 2 V4"),
    Food("M3 4 V9 Q6 14 9 9 V4 M6 4 V21 M18 21 V4 Q12 7 14 14 H18"),
    Cup(
        "M4 9 H17 V14 Q17 20 11 20 H10 Q4 20 4 14 Z M17 10 H19 C23 10 22 16 17 16 M7 3 Q5 5 7 6 M11 3 Q9 5 11 6 M15 3 Q13 5 15 6"
    ),
    Car("M3 15 V12 L6 5 H18 L21 12 V17 H3 Z M4 10 H20 M7 13 H8 M16 13 H17 M6 17 V20 M18 17 V20"),
    Bag("M5 8 H19 L21 21 H3 Z M8 11 V7 C8 1 16 1 16 7 V11"),
    Home("M2 11 L12 3 L22 11 M5 9 V21 H10 V14 H14 V21 H19 V9"),
    Gift(
        "M3 8 H21 V12 H3 Z M5 12 V21 H19 V12 M12 8 V21 M12 8 C12 0 3 2 6 7 L12 8 C12 0 21 2 18 7 Z"
    ),
    Coin(
        "M21 12 A9 9 0 1 0 3 12 A9 9 0 1 0 21 12 M8 7 L12 12 L16 7 M8 12 H16 M8 15 H16 M12 12 V18"
    ),
    Medical("M9 3 H15 V9 H21 V15 H15 V21 H9 V15 H3 V9 H9 Z"),
    Flight(
        "M2 13 L11 9 V5 Q12 0 13 5 V9 L22 13 V15 L13 13 V18 L16 20 V21 L12 20 L8 21 V20 L11 18 V13 L2 15 Z"
    ),
    Music(
        "M10 17 V5 L20 3 V15 M10 17 A3.5 3 0 1 0 3 17 A3.5 3 0 1 0 10 17 M20 15 A3 3 0 1 0 14 15 A3 3 0 1 0 20 15"
    ),
    Card("M5 5 H19 Q22 5 22 8 V16 Q22 19 19 19 H5 Q2 19 2 16 V8 Q2 5 5 5 Z M2 10 H22 M6 15 H10"),
    Folder("M3 6 Q3 4 5 4 H10 L13 7 H19 Q21 7 21 9 V18 Q21 20 19 20 H5 Q3 20 3 18 Z M4 10 H20"),
    Cloud("M6 18 C0 18 0 10 5 9 C8 0 19 4 18 10 C24 10 23 18 18 18 M12 21 V11 M8 15 L12 11 L16 15"),
    Note(
        "M18 11 V19 Q18 21 16 21 H5 Q3 21 3 19 V7 Q3 5 5 5 H12 M8 16 L9 12 L18 3 Q21 2 21 6 L12 15 Z"
    ),
    Trash("M4 6 H20 M9 6 V3 H15 V6 M6 6 L7 21 H17 L18 6 M10 10 V17 M14 10 V17"),
    Link(
        "M7 12 L5 14 C0 19 5 24 10 20 L14 16 Q17 13 13 10 M17 12 L19 10 C24 5 19 0 14 4 L10 8 Q7 11 11 14 M9 15 L15 9"
    ),
    Star("M12 2 L15 9 L22 10 L17 15 L18 22 L12 18 L6 22 L7 15 L2 10 L9 9 Z"),
    Bars("M4 6 H20 M4 12 H20 M4 18 H20"),
    Return("M8 5 L3 10 L8 15 M3 10 H15 C22 10 22 20 15 20 H12"),
}

@Composable
fun IconLine(symbol: Symbol, color: Color = palette.text, size: Int = 22, weight: Float = 1.85f) {
    val path = remember(symbol) { PathParser().parsePathString(symbol.path).toPath() }
    Canvas(Modifier.size(size.dp)) {
        scale(this.size.width / 24f, this.size.height / 24f, Offset.Zero) {
            drawPath(
                path,
                color,
                style = Stroke(weight, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

fun categorySymbol(tag: String) =
    when (tag) {
        "吃饭",
        "餐饮",
        "美食" -> Symbol.Food
        "零食",
        "饮品" -> Symbol.Cup
        "交通" -> Symbol.Car
        "住房",
        "房租" -> Symbol.Home
        "娱乐",
        "谷子" -> Symbol.Music
        "工资",
        "奖金",
        "利息",
        "投资收益" -> Symbol.Coin
        "兼职" -> Symbol.Note
        "礼金" -> Symbol.Gift
        "学习" -> Symbol.Book
        "旅行" -> Symbol.Flight
        "数码" -> Symbol.Card
        "医疗" -> Symbol.Medical
        "日用",
        "购物" -> Symbol.Bag
        "转账",
        "手续费" -> Symbol.Swap
        "退款" -> Symbol.Return
        else -> Symbol.Star
    }
