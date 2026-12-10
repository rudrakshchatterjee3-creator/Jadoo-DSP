package com.jadoo.amp.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.jadoo.amp.ui.theme.JadooTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * A screen that opens over the dashboard (AutoEQ, Parametric EQ, HearPrint,
 * Taste, the live chain).
 *
 * It lives in its own window so the keyboard, back and focus behave as a
 * screen, but the window's own animation and dim are switched off. It moves
 * exactly like Settings: in from the right on the standard spring, out to the
 * right, so every screen in the app enters and leaves the same way. A back
 * gesture drags it with the finger where the system reports progress.
 * [onDismiss] is called only after the exit has finished.
 *
 * [content] gets `close`: call it in place of flipping the caller's flag, so
 * the screen animates out. Back goes through it too, after any BackHandler
 * the screen registers itself. Under reduced motion it opens and closes at once.
 */
@Composable
fun JadooFullScreen(
    onDismiss: () -> Unit,
    content: @Composable (close: () -> Unit) -> Unit
) {
    val motion = JadooTheme.motion
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    val close: () -> Unit = remember(visible) { { visible.targetState = false } }
    val latestOnDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(visible) {
        snapshotFlow { !visible.targetState && !visible.currentState && visible.isIdle }.first { it }
        latestOnDismiss()
    }
    val backProgress = remember { Animatable(0f) }
    val settle = motion.standardSpec<Float>()

    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setWindowAnimations(0)
            window?.setDimAmount(0f)
        }
        // Registered before the screen's own handlers, so theirs still win.
        PredictiveBackHandler(enabled = visible.targetState) { events ->
            try {
                events.collect { backProgress.snapTo(it.progress) }
                close()
            } catch (cancelled: CancellationException) {
                backProgress.animateTo(0f, settle)
                throw cancelled
            }
        }
        AnimatedVisibility(
            visibleState = visible,
            enter = slideInHorizontally(motion.standardSpec()) { it } + fadeIn(motion.fade),
            exit = slideOutHorizontally(motion.exitSpec()) { it } + fadeOut(motion.exitSpec())
        ) {
            JadooScreenSurface(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = backProgress.value
                        translationX = p * size.width * 0.3f
                        scaleX = 1f - p * 0.06f
                        scaleY = 1f - p * 0.06f
                    }
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                color = MaterialTheme.colorScheme.surface
            ) {
                content(close)
            }
        }
    }
}
