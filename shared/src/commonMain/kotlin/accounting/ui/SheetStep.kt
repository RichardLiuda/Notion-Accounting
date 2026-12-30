package accounting.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection

/** The platform dialog owns system back. SheetStep owns the current level within it. */
val LocalSheetBack =
    staticCompositionLocalOf<@Composable (Boolean, () -> Unit) -> Unit> { { _, _ -> } }

internal data class SheetBack(val label: String, val leave: () -> Unit)

internal val LocalEditorBack = staticCompositionLocalOf<SheetBack?> { null }

/**
 * Both levels are mounted while they slide. Their labels may be identical, and the coordinates of
 * either one still change. Expose only the settled page as actionable.
 */
private fun Modifier.transitioning(moving: Boolean): Modifier =
    if (!moving) this
    else
        clearAndSetSemantics {}
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            }

@Composable
internal fun <T : Any> SheetStep(
    detail: T?,
    leave: () -> Unit,
    label: String = "返回",
    content: @Composable (T?) -> Unit,
) {
    val session = app
    val canLeave = !session.busy && !session.saving
    val holder = rememberSaveableStateHolder()
    val mirrored = LocalLayoutDirection.current == LayoutDirection.Rtl
    val stack = updateTransition(targetState = detail, label = "sheet detail")
    val moving = stack.isRunning || (stack.currentState == null) != (detail == null)
    LocalSheetBack.current(detail != null || moving) {
        if (detail != null && canLeave) leave()
    }
    stack.AnimatedContent(
        contentKey = { it != null },
        modifier = Modifier.fillMaxSize().transitioning(moving),
        transitionSpec = {
            val forward = targetState != null
            val sign = if (forward != mirrored) 1 else -1
            val timing =
                tween<androidx.compose.ui.unit.IntOffset>(290, easing = FastOutSlowInEasing)
            val motion =
                (slideInHorizontally(timing) { sign * if (forward) it else it / 4 } +
                    fadeIn(tween(180), initialAlpha = if (forward) 1f else .6f)) togetherWith
                    (slideOutHorizontally(timing) { -sign * if (forward) it / 4 else it } +
                        fadeOut(tween(240), targetAlpha = if (forward) .6f else 1f))
            motion.apply { targetContentZIndex = if (forward) 1f else -1f }
        },
    ) { target ->
        holder.SaveableStateProvider(if (target == null) "sheet" else "detail") {
            CompositionLocalProvider(
                LocalEditorBack provides
                    if (target == null) null
                    else SheetBack(label) { if (canLeave && detail != null) leave() }
            ) {
                content(target)
            }
        }
    }
}
