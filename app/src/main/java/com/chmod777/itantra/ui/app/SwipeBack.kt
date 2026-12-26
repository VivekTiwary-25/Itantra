package com.chmod777.itantra.ui.app

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.chmod777.itantra.rules.BackSwipe

/**
 * A swipe from the left edge does what the Back button does, so every question a screen asks before
 * leaving is still asked. Phones that go back by gesture have it already, and there this does nothing.
 */
@Composable
internal fun SwipeBack(
    enabled: Boolean,
    modifier: Modifier = Modifier,
    systemDoesIt: Boolean = WindowInsets.systemGestures.getLeft(LocalDensity.current, LocalLayoutDirection.current) > 0,
    content: @Composable BoxScope.() -> Unit,
) {
    val on = enabled && !systemDoesIt
    val dispatcher by rememberUpdatedState(LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher)
    var progress by remember { mutableFloatStateOf(0f) }
    Box(
        modifier.pointerInput(on) {
            if (!on) return@pointerInput
            val swipe = BackSwipe(EDGE.toPx(), viewConfiguration.touchSlop, FAR.toPx(), viewConfiguration.longPressTimeoutMillis)
            awaitEachGesture {
                // Looks before the screen does, but takes the finger away from it only when it is surely a swipe.
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (swipe.down(down.position.x, down.position.y, down.uptimeMillis) == BackSwipe.Is.SOMETHING_ELSE) return@awaitEachGesture
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                        // A second finger is a pinch or a mistake.
                        if (event.changes.size > 1) break
                        val state = swipe.moved(finger.position.x, finger.position.y, finger.uptimeMillis)
                        if (state == BackSwipe.Is.SOMETHING_ELSE) break
                        if (state == BackSwipe.Is.SWIPE) finger.consume()
                        progress = swipe.progress
                        if (!finger.pressed) {
                            if (swipe.up()) dispatcher?.onBackPressed()
                            break
                        }
                    }
                } finally {
                    progress = 0f
                }
            }
        }
    ) {
        content()
        if (progress > 0f) Box(
            Modifier.align(Alignment.CenterStart).size(44.dp)
                .graphicsLayer { translationX = (-44 + 56 * progress).dp.toPx(); alpha = 0.4f + 0.6f * progress }
                .clip(CircleShape).background(if (progress >= 1f) Ink.gold else Ink.surfaceRaised),
            contentAlignment = Alignment.Center
        ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = if (progress >= 1f) Ink.onGold else Ink.text) }
    }
}

/** Everything on a screen starts 20 dp in, so a finger that lands here means the edge. */
private val EDGE = 20.dp
private val FAR = 72.dp
