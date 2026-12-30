package accounting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable
fun LedgerContent(
    route: String,
    messages: Boolean = true,
    settingsHeader: (@Composable () -> Unit)? = null,
) {
    val s = app
    val arg = route.substringAfter('/', "")
    Box(Modifier.fillMaxSize().background(palette.canvas)) {
        if (s.failure) {
            Column(Modifier.align(Alignment.Center).padding(24.dp)) {
                Empty(Symbol.Folder, "无法打开本地账本", "原文件已保留。请检查存储空间后重试。", "重试") { s.load() }
            }
        } else if (s.book == null)
            CircularProgressIndicator(Modifier.align(Alignment.Center), color = palette.blue)
        else
            key(route, s.current.settings.bookId) {
                when (route.substringBefore('/')) {
                    Pages.QUICK -> QuickPage()
                    Pages.BOOK -> LedgerPage()
                    Pages.ACCOUNTS -> AccountsPage()
                    Pages.PLANS -> PlansPage()
                    Pages.REPORT -> StatisticsPage()
                    Pages.SETTINGS -> SettingsPage(settingsHeader)
                    "sync" -> SyncPage()
                    "connect" -> ConnectSheet(arg)
                    "originalConflict" -> OriginalConflictSheet(arg)
                    "resolve" -> ResolveSheet(arg)
                    "claim" -> ClaimsSheet(arg)
                    "legacyReview" -> LegacyReview()
                    "config" -> BookSheet()
                    "restore" -> RestoreSheet()
                    "categories" -> CategorySheet()
                    "deleted" -> DeletedPage()
                    "add",
                    "edit",
                    "post",
                    "refund",
                    "transfer" -> EntryEditor(route)
                    "entry" -> EntryDetail(arg)
                    "search",
                    "filter" -> FilterSheet(route == "search")
                    "newAccount",
                    "account" -> AccountSheet(arg)
                    "pocket" -> PocketPage(arg)
                    "rate" -> RateSheet(arg)
                    "rates" -> RatesPage()
                    "newPlan",
                    "plan" -> PlanEditor(arg)
                    "receive" -> ReceiptSheet(arg)
                    "range" -> RangeSheet()
                    "reportDay",
                    "reportMonth",
                    "reportTag",
                    "reportList" -> ReportDetails(route)
                    else -> Missing()
                }
            }
        if (messages && s.message.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .imePadding()
                    .padding(
                        bottom =
                            if (route != Pages.QUICK && route in Pages.roots) 112.dp else 72.dp,
                        start = 22.dp,
                        end = 22.dp,
                    )
                    .shadow(8.dp, RoundedCornerShape(20.dp))
                    .background(Color(0xf0232834), RoundedCornerShape(20.dp))
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = 18.dp, vertical = 13.dp)
            ) {
                Label(s.message, 15, white, medium)
            }
        }
    }
}
