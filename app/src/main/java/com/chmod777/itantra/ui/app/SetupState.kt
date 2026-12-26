package com.chmod777.itantra.ui.app

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chmod777.itantra.rules.SetupDone
import com.chmod777.itantra.rules.SetupProgress

/** What the user told the app about settings that no app can read, and whether the final card was seen. */
internal class SetupMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("setup", Context.MODE_PRIVATE)
    fun confirmed(id: String) = prefs.getBoolean(CONFIRMED + id, false)
    fun confirm(id: String, on: Boolean) = prefs.edit().putBoolean(CONFIRMED + id, on).apply()

    fun cardShows(progress: SetupProgress): Boolean {
        val card = SetupDone(prefs.getBoolean(SAID, false))
        return card.shows(progress.complete).also { prefs.edit().putBoolean(SAID, card.said).apply() }
    }

    fun cardSeen() = prefs.edit().putBoolean(SAID, true).apply()

    private companion object {
        const val CONFIRMED = "confirmed:"
        const val SAID = "card_seen"
    }
}

private fun SetupProgress.ink() = when (color) {
    SetupProgress.Color.RED -> Ink.sosLight
    SetupProgress.Color.AMBER -> Ink.gold
    SetupProgress.Color.GREEN -> GREEN
}

/** In the top bar of Home, until everything is set up. */
@Composable
internal fun SetupRing(progress: SetupProgress, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ink = progress.ink()
    Box(
        modifier.size(44.dp).clip(RoundedCornerShape(50)).clickable(onClick = onClick)
            .semantics { contentDescription = if (progress.complete) "Setup is complete" else "Setup is ${progress.percent} percent done" }
            .drawBehind {
                val line = 3.dp.toPx()
                val inset = 5.dp.toPx()
                val at = Offset(inset, inset)
                val box = Size(size.width - 2 * inset, size.height - 2 * inset)
                drawArc(Ink.line, 0f, 360f, false, at, box, style = Stroke(line))
                drawArc(ink, -90f, 360f * progress.percent / 100, false, at, box, style = Stroke(line, cap = StrokeCap.Round))
            },
        contentAlignment = Alignment.Center
    ) {
        if (progress.complete) Icon(Icons.Rounded.Check, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        else Text("${progress.percent}%", color = ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Said once. Closing it, going to another screen or leaving the app all count as seen. */
@Composable
internal fun SetupDoneCard(onSeen: () -> Unit, modifier: Modifier = Modifier) {
    val seen by rememberUpdatedState(onSeen)
    val activity = LocalContext.current.findActivity() as? ComponentActivity
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) seen() }
        activity?.lifecycle?.addObserver(observer)
        onDispose {
            activity?.lifecycle?.removeObserver(observer)
            // Turning the phone round is not leaving.
            if (activity?.isChangingConfigurations != true) seen()
        }
    }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(GREEN.copy(alpha = 0.16f)).padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Check, contentDescription = null, tint = GREEN, modifier = Modifier.size(20.dp))
        Text("All setup requirements are complete", color = Ink.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 14.dp))
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(50)).clickable(onClick = onSeen), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Close, contentDescription = "Close", tint = Ink.muted, modifier = Modifier.size(20.dp))
        }
    }
}

private val GREEN = Color(0xFF6FCF97)
