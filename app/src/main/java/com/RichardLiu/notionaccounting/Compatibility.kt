package com.RichardLiu.notionaccounting

import accounting.ui.*
import android.os.Build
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.view.WindowCompat
import kotlinx.coroutines.*

/** Only mounted if the native Vulkan host cannot initialize on this device. */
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

private data class StackFrame(val page: Destination, val depth: Int, val tab: Int)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompatibilityNavigation(vm: MobileModel) {
    val colors = palette
    val page = vm.stack.lastOrNull() ?: Destination(Pages.roots[vm.tab], Pages.titles[vm.tab])
    val previous =
        if (vm.stack.size >= 2) vm.stack[vm.stack.lastIndex - 1]
        else Destination(Pages.roots[vm.tab], Pages.titles[vm.tab])
    val layers = rememberSaveableStateHolder()
    val transition = remember { Animatable(0f) }
    val reduced = LocalReduced.current
    val density = LocalDensity.current
    val active = vm.modal
    // Keep the last editor mounted until the system sheet finishes moving out.
    var mounted by remember { mutableStateOf(active) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(active) {
        if (active != null) mounted = active
        else if (mounted != null) {
            if (sheetState.isVisible) sheetState.hide()
            mounted = null
        }
    }
    val capture = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Zero) }
    var gesture by remember { mutableStateOf(false) }
    var gestureDestination by remember { mutableStateOf<Destination?>(null) }
    PredictiveBackHandler(enabled = active == null && (vm.stack.isNotEmpty() || vm.tab != 0)) {
        events ->
        try {
            events.collect { event ->
                if (vm.stack.isNotEmpty() && !reduced) {
                    gesture = true
                    transition.snapTo(event.progress)
                }
            }
            if (gesture) {
                transition.animateTo(1f, tween(120))
                gestureDestination = previous
            }
            if (vm.stack.isEmpty()) vm.tab = 0 else vm.close()
        } catch (_: CancellationException) {
            withContext(NonCancellable) { transition.animateTo(0f, tween(135)) }
        } finally {
            gesture = false
            withContext(NonCancellable) { transition.snapTo(0f) }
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
                if (item.route == Pages.QUICK) {
                    Row(
                        Modifier.shadow(2.dp, CircleShape).background(colors.paper),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Round(Symbol.Wallet, "账户与转账", colors.text, size = 22) {
                            vm.open(Pages.ACCOUNTS, "账户", false)
                        }
                        Round(Symbol.Calendar, "计划", colors.text, size = 22) {
                            vm.open(Pages.PLANS, "计划", false)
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
                LedgerContent(item.route, messages = active == null)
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
        Box(
            Modifier.fillMaxSize()
                .navigationBarsPadding()
                .onGloballyPositioned { position = it.positionInRoot() }
                .drawWithContent {
                    if (Build.VERSION.SDK_INT >= 31 && vm.stack.isEmpty() && !reduced) {
                        capture.record { this@drawWithContent.drawContent() }
                        drawLayer(capture)
                    } else drawContent()
                }
        ) {
            if (gesture && previous != page)
                Box(
                    Modifier.graphicsLayer {
                        translationX = -size.width * .22f * (1f - transition.value)
                        alpha = .55f + .45f * transition.value
                    }
                ) {
                    layers.SaveableStateProvider(previous.route) { ClientScreen(previous) }
                }
            Box(Modifier.graphicsLayer { translationX = size.width * transition.value }) {
                AnimatedContent(
                    targetState = StackFrame(page, vm.stack.size, vm.tab),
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
                    label = "账本导航",
                ) { frame ->
                    layers.SaveableStateProvider(frame.page.route) { ClientScreen(frame.page) }
                }
                LaunchedEffect(page) {
                    withFrameNanos {}
                    gestureDestination = null
                }
            }
        }
        if (vm.stack.isEmpty() && WindowInsets.ime.getBottom(density) == 0) {
            val symbols = listOf(Symbol.Plus, Symbol.Chart, Symbol.Bars, Symbol.Gear)
            var origin by remember { mutableStateOf(Offset.Zero) }
            val shape = RoundedCornerShape(36.dp)
            val opaque = Build.VERSION.SDK_INT < 31 || reduced
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = pageInset, vertical = 10.dp)
                    .widthIn(max = 500.dp)
                    .fillMaxWidth()
                    .shadow(
                        11.dp,
                        shape,
                        ambientColor = Color.Black.copy(.24f),
                        spotColor = Color.Black.copy(.22f),
                    )
                    .clip(shape)
                    .onGloballyPositioned { origin = it.positionInRoot() }
                    .border(
                        .7.dp,
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(if (colors.dark) .3f else .94f),
                                colors.divider.copy(.55f),
                                Color.White.copy(.5f),
                            )
                        ),
                        shape,
                    )
            ) {
                if (!opaque) {
                    val radius = with(density) { 18.dp.toPx() }
                    Box(
                        Modifier.matchParentSize()
                            .graphicsLayer {
                                renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
                            }
                            .drawBehind {
                                with(drawContext.canvas) {
                                    save()
                                    translate(position.x - origin.x, position.y - origin.y)
                                    drawLayer(capture)
                                    restore()
                                }
                            }
                    )
                }
                SelectionTrack(
                    count = symbols.size,
                    selected = vm.tab,
                    tint = colors.text.copy(alpha = if (colors.dark) .13f else .065f),
                    modifier =
                        Modifier.fillMaxWidth()
                            .background(
                                colors.paper.copy(
                                    if (opaque) 1f else if (colors.dark) .82f else .73f
                                )
                            )
                            .padding(5.dp),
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
    mounted?.let { sheet ->
        val connection = sheet.route.startsWith("connect/")
        ModalBottomSheet(
            onDismissRequest = { if (!vm.session.saving) vm.modal = null },
            sheetState = sheetState,
            properties =
                ModalBottomSheetProperties(
                    securePolicy =
                        if (connection) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit
                ),
            containerColor = colors.canvas,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = null,
            contentWindowInsets = { WindowInsets.navigationBars },
        ) {
            val bounds = Modifier.fillMaxHeight(.94f).fillMaxWidth()
            // Older Android windows can focus a prefilled field as the dialog appears.
            // Keep the status rows visible until the user actually chooses an input.
            val content =
                if (connection) {
                    val start = remember(sheet) { FocusRequester() }
                    val keyboard = LocalSoftwareKeyboardController.current
                    LaunchedEffect(sheet) {
                        start.requestFocus()
                        keyboard?.hide()
                    }
                    bounds.focusRequester(start).focusable()
                } else bounds
            Box(content) {
                LedgerContent(sheet.route, messages = active != null)
            }
        }
    }
}
