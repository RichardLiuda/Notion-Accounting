package com.RichardLiu.notionaccounting

import accounting.ui.*
import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.*
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*

class MainActivity : ComponentActivity() {
    private val model by viewModels<MobileModel>()
    private val save =
        registerForActivityResult(CreateDocument("application/json")) { uri ->
            val text = model.pendingFile
            model.pendingFile = null
            if (uri != null && text != null)
                lifecycleScope.launch {
                    val ok =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                requireNotNull(contentResolver.openOutputStream(uri, "wt"))
                                    .bufferedWriter()
                                    .use { it.write(text) }
                            }
                                .isSuccess
                        }
                    model.session.notifyUser(if (ok) "备份已保存" else "文件写入失败")
                }
        }
    private val load =
        registerForActivityResult(OpenDocument()) { uri ->
            if (uri != null)
                lifecycleScope.launch {
                    val contents =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                                    val buffer = ByteArray(8192)
                                    val output = ByteArrayOutputStream()
                                    while (true) {
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        require(output.size() + count <= 64 * 1024 * 1024)
                                        output.write(buffer, 0, count)
                                    }
                                    output.toString("UTF-8")
                                }
                            }
                                .getOrNull()
                        }
                    if (contents != null) model.session.readBackup(contents)
                    else model.session.notifyUser("请检查文件大小和权限")
                }
        }
    private val ask =
        registerForActivityResult(RequestPermission()) { granted ->
            if (granted) model.alerts(model.pendingAlerts, false) else model.session.alertsDenied()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model.saveRequest = { save.launch(it) }
        model.loadRequest = {
            load.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
        }
        model.alertRequest = {
            if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (savedInstanceState == null) reminder(intent)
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
                AndroidNavigation(model)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        model.session.foreground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        reminder(intent)
    }

    private fun reminder(intent: Intent) {
        intent.getStringExtra(ReminderReceiver.EXTRA)?.let { model.session.openReminder(it) }
        intent.removeExtra(ReminderReceiver.EXTRA)
    }

    override fun onDestroy() {
        model.saveRequest = null
        model.loadRequest = null
        model.alertRequest = null
        super.onDestroy()
    }
}

private data class StackFrame(val page: Destination, val depth: Int, val tab: Int)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AndroidNavigation(vm: MobileModel) {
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
        Column(Modifier.fillMaxSize().background(colors.canvas)) {
            Row(
                Modifier.fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, top = 7.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!root) Round(Symbol.Left, "返回", colors.blue, colors.paper) { vm.close() }
                Label(
                    item.title,
                    if (root) 31 else 20,
                    weight = bold,
                    modifier =
                        Modifier.weight(1f)
                            .padding(horizontal = if (root) 5.dp else 10.dp)
                            .semantics { heading() },
                    lines = 2,
                )
                if (item.route == Pages.BOOK) {
                    Round(Symbol.Gear, "设置", colors.text, colors.paper, size = 21, diameter = 41) {
                        vm.open("settings", "设置", false)
                    }
                    Space(4)
                }
                if (root)
                    Round(Symbol.Plus, "记一笔", Color.White, actionBlue, 25, 42) {
                        vm.open("add", "记一笔", true)
                    }
            }
            Box(Modifier.weight(1f)) { LedgerContent(item.route, messages = active == null) }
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
        if (vm.stack.isEmpty()) {
            val symbols = listOf(Symbol.Book, Symbol.Wallet, Symbol.Calendar, Symbol.Chart)
            var origin by remember { mutableStateOf(Offset.Zero) }
            val shape = RoundedCornerShape(36.dp)
            val opaque = Build.VERSION.SDK_INT < 31 || reduced
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 19.dp, vertical = 10.dp)
                    .widthIn(max = 500.dp)
                    .fillMaxWidth()
                    .shadow(
                        17.dp,
                        shape,
                        ambientColor = Color.Black.copy(.24f),
                        spotColor = Color.Black.copy(.22f),
                    )
                    .clip(shape)
                    .onGloballyPositioned { origin = it.positionInRoot() }
                    .border(
                        1.dp,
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
                Row(
                    Modifier.fillMaxWidth()
                        .background(
                            colors.paper.copy(if (opaque) .98f else if (colors.dark) .81f else .74f)
                        )
                        .padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    symbols.forEachIndexed { index, symbol ->
                        val chosen = vm.tab == index
                        val tint = if (chosen) colors.blue else colors.text
                        Column(
                            Modifier.weight(1f)
                                .heightIn(min = 56.dp)
                                .clip(CircleShape)
                                .background(
                                    if (chosen) colors.blue.copy(.105f) else Color.Transparent
                                )
                                .clickable(role = Role.Tab) { vm.tab = index }
                                .semantics(mergeDescendants = true) { selected = chosen }
                                .padding(vertical = 5.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            IconLine(symbol, tint, 23, if (chosen) 2.35f else 1.85f)
                            Gap(3)
                            Label(Pages.titles[index], 12, tint, if (chosen) bold else medium)
                        }
                    }
                }
            }
        }
    }
    mounted?.let { sheet ->
        ModalBottomSheet(
            onDismissRequest = { if (!vm.session.saving) vm.modal = null },
            sheetState = sheetState,
            containerColor = colors.canvas,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = null,
            contentWindowInsets = { WindowInsets.navigationBars },
        ) {
            Box(Modifier.fillMaxHeight(.94f).fillMaxWidth()) {
                LedgerContent(sheet.route, messages = active != null)
            }
        }
    }
}
