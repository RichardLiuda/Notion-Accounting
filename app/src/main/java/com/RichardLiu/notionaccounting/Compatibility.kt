package com.RichardLiu.notionaccounting

import accounting.ui.*
import android.provider.Settings
import androidx.activity.*
import androidx.activity.compose.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowCompat
import kotlinx.coroutines.*

/** Used when the user prefers Compose or the UiUi surface could not start. */
internal fun MainActivity.showCompatibility(model: MobileModel) {
    setContent {
        val reduced =
            Settings.Global.getFloat(
                contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        LedgerTheme(model.session, android = true, reduced = reduced) {
            val light = !palette.dark
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
            CompatibilityNavigation(model)
        }
    }
}

@Composable
private fun GlassSetting(model: MobileModel) {
    val checked = model.useGlass
    val detail = model.glassSettingDetail
    // One accessible switch for the whole row. Keep the label stable when the hint changes.
    Panel(
        Modifier.clearAndSetSemantics {
            role = Role.Switch
            contentDescription = GLASS_SETTING_TITLE
            toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
            stateDescription = (if (checked) "已开启，" else "已关闭，") + detail
            onClick {
                model.setUseGlass(!model.useGlass)
                true
            }
        }
    ) {
        SwitchLine(GLASS_SETTING_TITLE, checked, detail, onChange = model::setUseGlass)
    }
    Gap(12)
    Panel {
        Line("快捷记账", "添加到控制中心", icon = Symbol.Plus) { model.tileRequest?.invoke() }
        Rule(58)
        val status = model.paymentStatus
        Line(
            "付款提醒",
            status.summary,
            icon = Symbol.Bell,
            accent = if (status.needsAttention) palette.orange else palette.blue,
            valueColor = if (status.needsAttention) palette.orange else palette.secondary,
        ) {
            model.open("paymentAlerts", "付款提醒", false)
        }
    }
    Gap(24)
}

private data class StackFrame(val page: Destination, val depth: Int, val tab: Int)

private class BackPreview(val frame: StackFrame, edge: Int) {
    val direction = if (edge == BackEventCompat.EDGE_RIGHT) -1f else 1f
    val progress = Animatable(0f)
    var committing = false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompatibilityNavigation(vm: MobileModel) {
    val colors = palette
    val page = vm.stack.lastOrNull() ?: Destination(Pages.roots[vm.tab], Pages.titles[vm.tab])
    val previous =
        if (vm.stack.size >= 2) vm.stack[vm.stack.lastIndex - 1]
        else Destination(Pages.roots[vm.tab], Pages.titles[vm.tab])
    val layers = rememberSaveableStateHolder()
    val frame = StackFrame(page, vm.stack.size, vm.tab)
    val navigation = updateTransition(frame, label = "账本导航")
    val reduced = LocalReduced.current
    val density = LocalDensity.current
    val active = vm.modal
    // Keep the last editor mounted until the system sheet finishes moving out.
    var mounted by remember { mutableStateOf(active) }
    fun canDismiss() =
        !vm.session.saving && !(vm.session.busy && vm.modal?.route?.startsWith("connect/") == true)
    val sheetState =
        rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { it != SheetValue.Hidden || vm.modal == null || canDismiss() },
        )
    LaunchedEffect(active) {
        if (active != null) mounted = active
        else if (mounted != null) {
            if (sheetState.isVisible) sheetState.hide()
            mounted = null
        }
    }
    var preview by remember { mutableStateOf<BackPreview?>(null) }
    var gestureDestination by remember { mutableStateOf<Destination?>(null) }
    PredictiveBackHandler(
        enabled = active == null && mounted == null && (frame.depth > 0 || frame.tab != 0)
    ) { events ->
        // During a push AnimatedContent still owns the parent's SaveableStateProvider. Never
        // mount it twice, and never complete a gesture on a new editor opened in the meantime.
        val canPreview =
            frame.depth > 0 &&
                !reduced &&
                previous.route != page.route &&
                navigation.currentState == frame &&
                !navigation.isRunning
        val blocked = preview?.committing == true || vm.session.saving
        fun current() =
            !blocked &&
                !vm.session.saving &&
                vm.modal == null &&
                vm.tab == frame.tab &&
                vm.stack.size == frame.depth &&
                (frame.depth == 0 || vm.stack.lastOrNull() === page)
        var local: BackPreview? = null
        try {
            events.collect { event ->
                if (canPreview && event.swipeEdge != BackEventCompat.EDGE_NONE && current()) {
                    val gesture =
                        local
                            ?: BackPreview(frame, event.swipeEdge).also {
                                local = it
                                preview = it
                            }
                    gesture.progress.snapTo(event.progress)
                }
            }
            if (!current()) return@PredictiveBackHandler
            // A second gesture can cancel the previous handler's coroutine. Once Android has
            // committed, finish this one transition exactly once before accepting another.
            withContext(NonCancellable) {
                local?.let {
                    it.committing = true
                    it.progress.animateTo(1f, tween(120))
                }
                if (current()) {
                    if (local != null) gestureDestination = previous
                    if (frame.depth == 0) vm.tab = 0 else vm.close()
                }
            }
        } catch (_: CancellationException) {
            local?.let { withContext(NonCancellable) { it.progress.animateTo(0f, tween(135)) } }
        } finally {
            if (preview === local) preview = null
        }
    }

    @Composable
    fun ClientScreen(item: Destination) {
        val root = item.route in Pages.roots
        val session = vm.session
        val titleFocus = remember { FocusRequester() }
        if (item.route == Pages.QUICK) {
            // On Android 8 clearing focus may return it to the amount field when the IME resets.
            // Put keyboard focus on the heading after a successful commit.
            val keyboard = LocalSoftwareKeyboardController.current
            val entry = session.editedEntry
            var lastEntry by remember { mutableStateOf(entry) }
            LaunchedEffect(entry) {
                if (entry != null && lastEntry != entry && active == null) {
                    titleFocus.requestFocus()
                    keyboard?.hide()
                }
                lastEntry = entry
            }
        }
        Column(Modifier.fillMaxSize().background(colors.canvas)) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(
                        start = if (root) pageInset else 14.dp,
                        end = pageInset,
                        top = 10.dp,
                        bottom = 6.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!root)
                    Round(Symbol.Left, "返回", colors.text, colors.paper, diameter = 44) {
                        vm.close()
                    }
                Label(
                    if (item.route == "quick") "添加交易" else item.title,
                    if (root) 32 else 19,
                    weight = bold,
                    modifier =
                        Modifier.weight(1f)
                            .padding(horizontal = if (root) 0.dp else 10.dp)
                            .then(
                                if (item.route == Pages.QUICK)
                                    Modifier.focusRequester(titleFocus).focusable()
                                else Modifier
                            )
                            .semantics { heading() },
                    lines = 2,
                )
                if (vm.session.book == null) {
                    Spacer(Modifier.height(44.dp))
                } else if (item.route == Pages.QUICK) {
                    Row(
                        Modifier.shadow(2.dp, CircleShape).background(colors.paper),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Round(Symbol.Wallet, "账户与转账", colors.text, size = 22) {
                            vm.open(Pages.ACCOUNTS, "账户", false)
                        }
                        Round(Symbol.Calendar, "收入计划", colors.text, size = 22) {
                            vm.open(Pages.PLANS, "收入计划", false)
                        }
                    }
                } else if (item.route == Pages.REPORT || item.route == Pages.BOOK) {
                    Round(Symbol.Plus, "记一笔", colors.text, colors.paper, 25, 44) { vm.select(0) }
                }
            }
            Box(
                Modifier.weight(1f)
                    .padding(
                        bottom =
                            if (item.route == "quick" && WindowInsets.ime.getBottom(density) == 0)
                                84.dp
                            else 0.dp
                    )
            ) {
                if (vm.session.book == null && !vm.session.failure) LedgerLoading(item.route)
                else if (item.route == "paymentAlerts") PaymentAlertsPage(vm)
                else LedgerContent(item.route, messages = active == null) { GlassSetting(vm) }
            }
        }
    }
    // Keep the preview's list and its SaveableStateProvider alive as they move from the
    // background into AnimatedContent. A second mount in the same frame loses scroll state.
    val renderPage by
        rememberUpdatedState<@Composable (Destination) -> Unit> { item ->
            layers.SaveableStateProvider(item.route) { ClientScreen(item) }
        }
    val pageLayer = remember { movableContentOf<Destination> { item -> renderPage(item) } }

    @Composable
    fun BoxScope.BottomTabs() {
        if (WindowInsets.ime.getBottom(density) == 0) {
            val symbols = listOf(Symbol.Plus, Symbol.Chart, Symbol.Bars, Symbol.Gear)
            // A solid bar avoids recording and blurring the whole screen on every scroll.
            val shape = RoundedCornerShape(36.dp)
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = pageInset, vertical = 10.dp)
                    .widthIn(max = 500.dp)
                    .fillMaxWidth()
                    .shadow(5.dp, shape)
                    .background(colors.paper)
                    .border(.5.dp, colors.divider, shape)
            ) {
                SelectionTrack(
                    count = symbols.size,
                    selected = vm.tab,
                    tint = colors.text.copy(alpha = if (colors.dark) .13f else .065f),
                    modifier = Modifier.fillMaxWidth().padding(5.dp),
                    onSelect = { vm.tab = it },
                ) { preview ->
                    symbols.forEachIndexed { index, symbol ->
                        val chosen = preview == index
                        val tint = if (chosen) colors.blue else colors.text
                        Column(
                            Modifier.weight(1f)
                                .heightIn(min = 56.dp)
                                .clip(CircleShape)
                                .selectable(vm.tab == index, role = Role.Tab) { vm.tab = index }
                                .padding(vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            IconLine(symbol, tint, 23, if (chosen) 2.35f else 1.85f)
                            Gap(3)
                            Label(
                                Pages.titles[index],
                                12,
                                tint,
                                if (chosen) bold else medium,
                            )
                        }
                    }
                }
            }
        }
    }
    Box(
        Modifier.fillMaxSize()
            .background(colors.canvas)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
            )
    ) {
        Box(Modifier.fillMaxSize().navigationBarsPadding()) {
            val gesture = preview?.takeIf { it.frame == frame && active == null }
            if (gesture != null)
                Box(
                    Modifier.fillMaxSize()
                        .clearAndSetSemantics {}
                        .graphicsLayer {
                            val progress = gesture.progress.value
                            translationX = -gesture.direction * size.width * .22f * (1f - progress)
                            alpha = .55f + .45f * progress
                        }
                ) {
                    pageLayer(previous)
                    if (frame.depth == 1) BottomTabs()
                }
            Box(
                Modifier.graphicsLayer {
                    translationX =
                        if (gesture == null) 0f
                        else gesture.direction * size.width * gesture.progress.value
                }
            ) {
                navigation.AnimatedContent(
                    contentKey = { it.page.route },
                    transitionSpec = {
                        when {
                            reduced ||
                                initialState.tab != targetState.tab ||
                                gestureDestination == targetState.page ->
                                EnterTransition.None togetherWith ExitTransition.None
                            targetState.depth > initialState.depth ->
                                slideInHorizontally(tween(275)) { it } togetherWith
                                    (slideOutHorizontally(tween(275)) { -it / 4 } +
                                        fadeOut(tween(275), .65f))
                            else ->
                                (slideInHorizontally(tween(245)) { -it / 4 } +
                                    fadeIn(tween(245), .65f)) togetherWith
                                    slideOutHorizontally(tween(245)) { it }
                        }.apply {
                            targetContentZIndex =
                                if (targetState.depth > initialState.depth) 1f else -1f
                        }
                    },
                ) { layer ->
                    pageLayer(layer.page)
                }
                LaunchedEffect(page) {
                    withFrameNanos {}
                    gestureDestination = null
                }
            }
        }
        if (vm.stack.isEmpty()) BottomTabs()
    }
    mounted?.let { sheet ->
        val connection = sheet.route.startsWith("connect/")
        ModalBottomSheet(
            onDismissRequest = { if (sheet === vm.modal && canDismiss()) vm.modal = null },
            sheetState = sheetState,
            properties =
                ModalBottomSheetProperties(
                    shouldDismissOnBackPress = canDismiss(),
                    securePolicy =
                        if (connection) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit,
                ),
            containerColor = colors.canvas,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = null,
            contentWindowInsets = { WindowInsets.navigationBars },
        ) {
            val bounds = Modifier.fillMaxHeight(.94f).fillMaxWidth()
            // Android 8 can auto-focus the first editable field, even when empty. On
            // read-first sheets this obscures the list and consumes the first Back.
            val readFirst =
                when (sheet.route.substringBefore('/')) {
                    "connect",
                    "categories",
                    "legacyReview",
                    "filter",
                    "receive" -> true
                    else -> false
                }
            val content =
                if (readFirst) {
                    val start = remember(sheet) { FocusRequester() }
                    val keyboard = LocalSoftwareKeyboardController.current
                    LaunchedEffect(sheet) {
                        start.requestFocus()
                        keyboard?.hide()
                    }
                    bounds.focusRequester(start).focusable()
                } else bounds
            Box(content) {
                CompositionLocalProvider(
                    LocalSheetBack provides
                        { enabled, leave ->
                            BackHandler(enabled = enabled, onBack = leave)
                        }
                ) {
                    LedgerContent(sheet.route, messages = active != null)
                }
            }
        }
    }
}
