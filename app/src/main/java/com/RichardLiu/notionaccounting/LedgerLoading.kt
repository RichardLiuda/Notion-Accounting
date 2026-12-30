package com.RichardLiu.notionaccounting

import accounting.ui.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

internal const val LOADING_LEDGER = "正在打开本地账本"

/** Only the first local read uses this view. Refreshes keep the real, interactive content. */
@Composable
internal fun LedgerLoading(route: String) {
    val tile = route == "quickTile"
    val quick = tile || route == Pages.QUICK
    val inset = if (tile) 0.dp else pageInset
    Column(
        Modifier.widthIn(max = if (quick) 680.dp else 700.dp)
            .fillMaxSize()
            .padding(horizontal = inset)
            .clearAndSetSemantics {
                contentDescription = LOADING_LEDGER
                liveRegion = LiveRegionMode.Polite
                progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
            },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.fillMaxWidth().weight(1f).clipToBounds(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Gap(if (tile) 0 else if (quick) 12 else 8)
            if (quick || route == Pages.REPORT) {
                Bar(44, pill = true)
                Gap(if (tile) 8 else if (quick) 28 else 12)
            }
            when {
                quick -> {
                    Bar(14, .22f)
                    Gap(if (tile) 10 else 16)
                    Bar(if (tile) 34 else 44, .36f)
                    Gap(if (tile) 14 else 34)
                    LoadingGroup(2)
                    if (tile) {
                        repeat(4) {
                            Gap(6)
                            Bar(42)
                        }
                    } else {
                        Gap(22)
                        LoadingGroup(1)
                    }
                }
                route == Pages.REPORT || route == Pages.BOOK -> {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Bar(48, .5f, pill = true)
                        Bar(48, .56f, pill = true)
                    }
                    Gap(9)
                    Panel {
                        Column(Modifier.fillMaxWidth().padding(20.dp)) {
                            Bar(14, .27f)
                            Gap(28)
                            Bar(32, .5f)
                            Gap(42)
                            Row {
                                Bar(20, .32f)
                                Space(40)
                                Bar(20, .6f)
                            }
                        }
                    }
                    Gap(14)
                    LoadingGroup(if (route == Pages.REPORT) 1 else 3)
                }
                else -> {
                    LoadingGroup(1)
                    Gap(12)
                    LoadingGroup(2)
                    Gap(24)
                    LoadingGroup(1)
                    Gap(48)
                    LoadingGroup(4)
                }
            }
        }
        if (quick) {
            Gap(8)
            Bar(52, pill = true)
            if (!tile) Gap(12)
        }
    }
}

@Composable
private fun LoadingGroup(count: Int) {
    Panel {
        repeat(count) { i ->
            if (i > 0) Rule()
            Row(
                Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Bar(14, .2f)
                Bar(14, .27f)
            }
        }
    }
}

@Composable
private fun Bar(height: Int, width: Float = 1f, pill: Boolean = false) {
    Spacer(
        Modifier.fillMaxWidth(width)
            .height(height.dp)
            .background(
                palette.text.copy(alpha = if (palette.dark) .13f else .075f),
                if (pill) CircleShape else RoundedCornerShape(8.dp),
            )
    )
}
