package com.chmod777.itantra.ui.app

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.rules.PlanConfig
import kotlinx.coroutines.launch
import kotlin.math.hypot

/**
 * The SOS button. It has to be held, so that a pocket cannot ask for help, and it shows and shakes
 * all the way, so that someone who cannot look at the screen knows that it is working. The fill
 * grows out of the finger and turns from gold to red. Letting go early sends nothing.
 */
@Composable
internal fun HoldSosButton(
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    holdMs: Long = PlanConfig.DEFAULT.sosHoldMs,
) {
    val scope = rememberCoroutineScope()
    val vibrator = rememberVibrator()
    val fill = remember { Animatable(0f) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    var holding by remember { mutableStateOf(false) }
    var letGoEarly by remember { mutableStateOf(false) }
    val send by rememberUpdatedState(onSend)
    DisposableEffect(vibrator) { onDispose { if (holding) vibrator?.cancel() } }

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Ink.sosSurface)
            .drawBehind {
                if (fill.value == 0f) return@drawBehind
                // Far enough to cover the corner furthest from the finger.
                val reach = hypot(maxOf(finger.x, size.width - finger.x), maxOf(finger.y, size.height - finger.y))
                drawCircle(lerp(Ink.gold, Ink.sos, fill.value), radius = reach * fill.value, center = finger)
            }
            // For people who use a screen reader and cannot hold a finger still for five seconds.
            .semantics { onLongClick("Send an SOS") { send(); true } }
            .pointerInput(holdMs) {
                awaitEachGesture {
                    finger = awaitFirstDown().also { it.consume() }.position
                    holding = true
                    letGoEarly = false
                    vibrator.shake(VibrationEffect.createWaveform(longArrayOf(0, 90, 210), 0))
                    val growing = scope.launch {
                        fill.snapTo(0f)
                        fill.animateTo(1f, tween(holdMs.toInt(), easing = LinearEasing))
                    }
                    // Null when the time was up with the finger still down.
                    val released = withTimeoutOrNull(holdMs) {
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        true
                    }
                    holding = false
                    growing.cancel()
                    vibrator?.cancel()
                    if (released == null) {
                        vibrator.shake(VibrationEffect.createOneShot(700, 255))
                        send()
                    } else {
                        letGoEarly = true
                    }
                    scope.launch { fill.animateTo(0f, tween(180)) }
                }
            }
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        val covered = fill.value > 0.5f
        Text("SOS", color = if (covered) Color.White else Ink.sosLight, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(
            when {
                holding -> "Keep holding. Let go to cancel."
                letGoEarly -> "Not sent. Hold for ${holdMs / 1000} seconds to send."
                else -> "Hold for ${holdMs / 1000} seconds to ask anyone nearby for help"
            },
            color = if (covered) Color.White else Ink.body,
            fontSize = 14.sp
        )
    }
}

@Composable
private fun rememberVibrator(): Vibrator? {
    val context = LocalContext.current
    return remember(context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
    }
}

/** As an alarm, because touch feedback is switched off on many phones. */
private fun Vibrator?.shake(effect: VibrationEffect) {
    @Suppress("DEPRECATION")
    runCatching { this?.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()) }
}
