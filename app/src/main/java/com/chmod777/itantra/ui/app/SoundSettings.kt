package com.chmod777.itantra.ui.app

import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.chmod777.itantra.rules.AutoSend
import com.chmod777.itantra.rules.ContactAlertSettings
import com.chmod777.itantra.service.SoundPlayer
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
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.rules.ContactSound
import com.chmod777.itantra.rules.DayWindow
import com.chmod777.itantra.rules.SosReceiving
import com.chmod777.itantra.rules.TestRing
import androidx.compose.foundation.layout.heightIn
import com.chmod777.itantra.service.AlertCenter

@Composable
internal fun SwitchRow(title: String, about: String, checked: Boolean, onChange: (Boolean) -> Unit) = Row(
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
internal fun ReceivingChoice(chosen: SosReceiving, onChoose: (SosReceiving) -> Unit) = Choice(
    listOf(
        Triple(SosReceiving.NORMAL, "Tell me once", "One ordinary notification. It never repeats and never gets louder."),
        Triple(SosReceiving.FIRST_RESPONDER, "First responder", "A loud alarm, also in silent mode, that repeats for up to 15 minutes until you look."),
        Triple(SosReceiving.OFF, "Off", "You are never asked."),
    ),
    chosen, onChoose,
)

@Composable
internal fun QuietHours() {
    val context = LocalContext.current
    val window by AlertCenter.settings.quietHours.collectAsState()
    fun pick(minutes: Int, onPicked: (Int) -> Unit) = pickTime(context, minutes, onPicked)
    SwitchRow("Quiet hours", "Messages still arrive, without a sound. First responder alarms still ring.", window != null) { on ->
        AlertCenter.settings.setQuietHours(if (on) DayWindow(22 * 60, 7 * 60) else null)
    }
    window?.let { now ->
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { pick(now.fromMinute) { AlertCenter.settings.setQuietHours(now.copy(fromMinute = it)) } }) { Text("From ${clock(now.fromMinute)}", color = Ink.gold, fontSize = 15.sp) }
            TextButton(onClick = { pick(now.toMinute) { AlertCenter.settings.setQuietHours(now.copy(toMinute = it)) } }) { Text("to ${clock(now.toMinute)}", color = Ink.gold, fontSize = 15.sp) }
        }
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

internal fun clock(minutes: Int) = "%02d:%02d".format(minutes / 60, minutes % 60)

private fun pickTime(context: Context, minutes: Int, onPicked: (Int) -> Unit) =
    TimePickerDialog(context, { _, h, m -> onPicked(h * 60 + m) }, minutes / 60, minutes % 60, true).show()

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

@Composable
internal fun ContactSoundDialog(contact: TrustedContact, onClose: () -> Unit) {
    val person = contact.nodeId.toHex()
    val context = LocalContext.current
    var settings by remember(person) { mutableStateOf(AlertCenter.settings.forContact(person)) }
    fun save(next: ContactAlertSettings) {
        settings = next
        AlertCenter.settings.setForContact(person, next)
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Ink.night,
        title = { Text("When ${contact.localName} writes", color = Ink.text, fontSize = 20.sp) },
        text = {
          Column(Modifier.verticalScroll(rememberScrollState())) {
            Choice(
                listOf(
                    Triple(ContactSound.CHIME, "Small chime", ""),
                    Triple(ContactSound.VIBRATE, "Vibrate", ""),
                    Triple(ContactSound.READ_ALOUD, "Read aloud", "Spoken at once, whoever is near you."),
                    Triple(ContactSound.RING, "Ring loudly", "Like a phone call, once."),
                ),
                settings.sound,
                { save(settings.copy(sound = it)) },
            )
            Spacer(Modifier.height(18.dp))
            Text("Ring like an alarm", color = Ink.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Text("Also in silent mode, in quiet hours and with the phone locked. It rings for a minute, up to five times, until you look.", color = Ink.muted, fontSize = 13.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(8.dp))
            SwitchRow("If it sounds serious", "This phone looks for words like \"accident\" or \"hospital\". It can miss some.", settings.ringIfSerious) { save(settings.copy(ringIfSerious = it)) }
            Spacer(Modifier.height(8.dp))
            SwitchRow("At certain hours", "Every message in these hours.", settings.priorityHours != null) { on ->
                save(settings.copy(priorityHours = if (on) DayWindow(22 * 60, 7 * 60) else null))
            }
            settings.priorityHours?.let { hours ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { pickTime(context, hours.fromMinute) { save(settings.copy(priorityHours = hours.copy(fromMinute = it))) } }) { Text("From ${clock(hours.fromMinute)}", color = Ink.gold, fontSize = 15.sp) }
                    TextButton(onClick = { pickTime(context, hours.toMinute) { save(settings.copy(priorityHours = hours.copy(toMinute = it))) } }) { Text("to ${clock(hours.toMinute)}", color = Ink.gold, fontSize = 15.sp) }
                }
            }
            if (settings.ringIfSerious || settings.priorityHours != null) {
                if (SoundPlayer.totalSilence(context)) WarningStrip("This phone is in total silence now. ${contact.localName}'s message cannot ring while it stays on.", Modifier.padding(top = 8.dp))
                else if (!canCoverTheScreen(context)) WarningStrip("It will ring, but not light up a locked screen. Allow that under Setup.", Modifier.padding(top = 8.dp))
                TestRingRow()
            }
          }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done", color = Ink.gold) } }
    )
}
