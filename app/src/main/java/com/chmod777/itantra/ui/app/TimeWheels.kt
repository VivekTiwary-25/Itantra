package com.chmod777.itantra.ui.app

import android.text.format.DateFormat
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.rules.ClockStyle
import com.chmod777.itantra.rules.DayWindow
import com.chmod777.itantra.rules.WheelTime
import com.chmod777.itantra.rules.inWords
import com.chmod777.itantra.service.AlertCenter
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull

/** Whether times count to twelve: the user's own choice, or else what the phone does. */
@Composable
internal fun twelveHourClock(): Boolean {
    val style by AlertCenter.settings.clockStyle.collectAsState()
    return when (style) {
        ClockStyle.H24 -> false
        ClockStyle.H12 -> true
        ClockStyle.PHONE -> !DateFormat.is24HourFormat(LocalContext.current)
    }
}

/** From and to, each opening its wheels, and what the two mean together. */
@Composable
internal fun HoursRow(hours: DayWindow, twelveHour: Boolean, onChange: (DayWindow) -> Unit) {
    // 1 is the start and 2 the end. Zero when nothing is being changed.
    var changing by rememberSaveable { mutableStateOf(0) }
    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { changing = 1 }) { Text("From ${WheelTime(hours.fromMinute, twelveHour)}", color = Ink.gold, fontSize = 16.sp) }
        TextButton(onClick = { changing = 2 }) { Text("to ${WheelTime(hours.toMinute, twelveHour)}", color = Ink.gold, fontSize = 16.sp) }
    }
    Text(hours.inWords(), color = Ink.muted, fontSize = 13.sp, modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
    if (changing != 0) {
        TimeDialog(
            title = if (changing == 1) "From" else "Until",
            minutes = if (changing == 1) hours.fromMinute else hours.toMinute,
            twelveHour = twelveHour,
            onDone = {
                onChange(if (changing == 1) hours.copy(fromMinute = it) else hours.copy(toMinute = it))
                changing = 0
            },
            onCancel = { changing = 0 },
        )
    }
}

@Composable
internal fun TimeDialog(title: String, minutes: Int, twelveHour: Boolean, onDone: (Int) -> Unit, onCancel: () -> Unit) {
    var chosen by rememberSaveable { mutableStateOf(minutes) }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Ink.surfaceRaised,
        title = { Text(title, color = Ink.text) },
        text = { TimeWheels(WheelTime(chosen, twelveHour)) { chosen = it.minuteOfDay } },
        confirmButton = { TextButton(onClick = { onDone(chosen) }) { Text("Set", color = Ink.gold) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = Ink.text) } },
    )
}

@Composable
internal fun TimeWheels(time: WheelTime, onChange: (WheelTime) -> Unit) {
    // Several wheels can be rolling at once, and each one answers for the time as it is by then.
    val now by rememberUpdatedState(time)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(ROW).clip(RoundedCornerShape(14.dp)).background(Ink.inset))
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            time.wheels().forEachIndexed { i, wheel ->
                if (i == 2) Text(":", color = Ink.text, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
                DigitWheel(wheel, Modifier.width(if (i == 4) 66.dp else 46.dp)) { onChange(now.turned(i, it)) }
            }
        }
    }
}

@Composable
private fun DigitWheel(wheel: WheelTime.Wheel, modifier: Modifier, onTurned: (Int) -> Unit) {
    val list = rememberLazyListState(wheel.chosen)
    val row = with(LocalDensity.current) { ROW.toPx() }
    val middle by remember(list) { derivedStateOf { list.firstVisibleItemIndex + if (list.firstVisibleItemScrollOffset > row / 2) 1 else 0 } }
    val shown by rememberUpdatedState(wheel)
    val turned by rememberUpdatedState(onTurned)
    val view = LocalView.current
    // Another wheel can change this one: with a 2 in front of the hour, a 7 becomes a 3.
    LaunchedEffect(wheel.options, wheel.chosen) { if (!list.isScrollInProgress && list.firstVisibleItemIndex != wheel.chosen) list.scrollToItem(wheel.chosen) }
    LaunchedEffect(list) {
        // Where it came to rest. A jump can begin and end between two looks, so the place counts and not the movement.
        snapshotFlow { if (list.isScrollInProgress) null else middle }.drop(1).filterNotNull().collect {
            val at = it.coerceIn(shown.options.indices)
            if (at != shown.chosen) turned(at)
        }
    }
    LaunchedEffect(list) { snapshotFlow { middle }.drop(1).collect { if (list.isScrollInProgress) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } }
    LazyColumn(
        state = list,
        flingBehavior = rememberSnapFlingBehavior(list),
        contentPadding = PaddingValues(vertical = ROW),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.height(ROW * 3).semantics {
            contentDescription = wheel.name
            stateDescription = wheel.options[wheel.chosen]
            // Rolling a wheel is hard with a screen reader, so it can also be moved one step at a time.
            customActions = listOf(
                CustomAccessibilityAction("Next") { (wheel.chosen < wheel.options.lastIndex).also { if (it) onTurned(wheel.chosen + 1) } },
                CustomAccessibilityAction("Previous") { (wheel.chosen > 0).also { if (it) onTurned(wheel.chosen - 1) } },
            )
        },
    ) {
        itemsIndexed(wheel.options) { i, option ->
            val here = i == middle
            Box(
                Modifier.fillMaxWidth().height(ROW).clickable(remember { MutableInteractionSource() }, indication = null) { onTurned(i) },
                contentAlignment = Alignment.Center,
            ) {
                Text(option, color = if (here) Ink.gold else Ink.quiet, fontSize = if (option.length > 1) 20.sp else 30.sp, fontWeight = if (here) FontWeight.SemiBold else FontWeight.Normal, textAlign = TextAlign.Center)
            }
        }
    }
}

private val ROW = 52.dp
