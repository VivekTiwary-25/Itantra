package com.chmod777.itantra.ui.app

import com.chmod777.itantra.rules.AutoSend
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.rules.ClockStyle
import com.chmod777.itantra.rules.DayWindow
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.rules.TestRing
import androidx.compose.foundation.layout.heightIn
import com.chmod777.itantra.service.AlertCenter

@Composable
internal fun SwitchRow(title: String, about: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.surface).padding(horizontal = 16.dp, vertical = 14.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Column(Modifier.weight(1f)) {
        Text(title, color = Ink.text, fontSize = 16.sp)
        Spacer(Modifier.height(2.dp))
        Text(about, color = Ink.muted, fontSize = 13.sp)
    }
    Spacer(Modifier.width(12.dp))
    Switch(
        checked = checked,
        onCheckedChange = onChange,
        enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Ink.onGold, checkedTrackColor = Ink.gold, uncheckedThumbColor = Ink.muted, uncheckedTrackColor = Ink.inset,
        )
    )
}

@Composable
internal fun LinkRow(title: String, about: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 18.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Column(Modifier.weight(1f)) {
        Text(title, color = Ink.text, fontSize = 16.sp)
        Spacer(Modifier.height(2.dp))
        Text(about, color = Ink.muted, fontSize = 13.sp)
    }
    Text("\u2192", color = Ink.quiet, fontSize = 16.sp)
}

/** One of several, all visible, with what each one means. */
@Composable
internal fun <T> Choice(options: List<Triple<T, String, String>>, chosen: T, onChoose: (T) -> Unit, modifier: Modifier = Modifier) =
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, title, about) ->
            val selected = value == chosen
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) Ink.surfaceRaised else Ink.surface)
                    .clickable { onChoose(value) }
                    .padding(horizontal = 16.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(12.dp).clip(RoundedCornerShape(50)).background(if (selected) Ink.gold else Ink.line))
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(title, color = Ink.text, fontSize = 16.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    if (about.isNotEmpty()) Text(about, color = Ink.muted, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
        }
    }

@Composable
internal fun ReceivingChoice(chosen: SosReceiving, onChoose: (SosReceiving) -> Unit) = Column {
    Choice(
        listOf(
            Triple(SosReceiving.NORMAL, "Tell me once", "One ordinary notification. It never repeats and never gets louder."),
            Triple(SosReceiving.FIRST_RESPONDER, "First responder", "A loud alarm, also in silent mode, that repeats for up to 15 minutes until you look."),
            Triple(SosReceiving.OFF, "Off", "You are never asked."),
        ),
        chosen, onChoose,
    )
    if (chosen == SosReceiving.FIRST_RESPONDER) {
        var on by remember { mutableStateOf(AlertCenter.settings.flashForSos) }
        Spacer(Modifier.height(8.dp))
        SwitchRow("Flash light for SOS", "On a locked or dark phone, the first ring flashes the screen and the flashlight. At most 2 flashes a second.", on) {
            on = it
            AlertCenter.settings.flashForSos = it
        }
    }
}

@Composable
internal fun QuietHours() {
    val window by AlertCenter.settings.quietHours.collectAsState()
    SwitchRow("Quiet hours", "Messages still arrive, without a sound. First responder alarms still ring.", window != null) { on ->
        AlertCenter.settings.setQuietHours(if (on) DayWindow(22 * 60, 7 * 60) else null)
    }
    window?.let { now -> HoursRow(now, twelveHourClock(), AlertCenter.settings::setQuietHours) }
}

/** For the hours above and for each contact's own. */
@Composable
internal fun ClockChoice() {
    val style by AlertCenter.settings.clockStyle.collectAsState()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Show hours as", color = Ink.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
        listOf(ClockStyle.PHONE to "Like the phone", ClockStyle.H12 to "AM/PM", ClockStyle.H24 to "24 h").forEach { (value, label) ->
            val chosen = value == style
            Text(
                label, color = if (chosen) Ink.text else Ink.muted, fontSize = 13.sp, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(50)).background(if (chosen) Ink.surfaceRaised else Ink.night)
                    .clickable { AlertCenter.settings.setClockStyle(value) }.padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }
    }
}

/** What happens after "iTantra is on" was swiped away. */
@Composable
internal fun KeepInformed() {
    var on by remember { mutableStateOf(AlertCenter.settings.keepInformed) }
    SwitchRow("Keep me informed", "If you swipe away the \"iTantra is on\" notification, it comes back after about 2 minutes, without a sound.", on) {
        on = it
        AlertCenter.settings.keepInformed = it
    }
}

@Composable
internal fun AutoSendChoice() {
    var chosen by remember { mutableStateOf(AlertCenter.settings.autoSend) }
    Choice(
        listOf(
            Triple(AutoSend.AFTER_5, "After 5 seconds of silence", "You see it count down. Talking again or touching the text stops it."),
            Triple(AutoSend.AFTER_10, "After 10 seconds of silence", ""),
            Triple(AutoSend.OFF, "Never", "It goes out when you tap Send."),
        ),
        chosen, { chosen = it; AlertCenter.settings.autoSend = it },
    )
}

/** Rings exactly like a real one, so that nobody finds out at night what their phone does not allow. */
@Composable
internal fun TestRingRow() {
    val step by AlertCenter.testRingStep.collectAsState()
    TestRingRow(step, AlertCenter::testRing)
}

@Composable
internal fun TestRingRow(step: TestRing.Step, onTest: () -> Unit) {
    val ready = step == TestRing.Step.Ready
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (step) {
                TestRing.Step.Ready -> "Try it with the phone locked and silent."
                is TestRing.Step.Counting -> "Lock your phone now."
                TestRing.Step.Ringing -> "Ringing."
            },
            color = if (ready) Ink.muted else Ink.text, fontSize = if (ready) 13.sp else 16.sp, lineHeight = 21.sp, modifier = Modifier.weight(1f)
        )
        if (step is TestRing.Step.Counting) Text("${step.seconds}", color = Ink.gold, fontSize = 38.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 18.dp))
        else TextButton(onClick = onTest, enabled = ready) { Text("TEST RING", color = if (ready) Ink.gold else Ink.quiet, fontWeight = FontWeight.SemiBold) }
    }
}
