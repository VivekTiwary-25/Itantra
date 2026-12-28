package com.chmod777.itantra.ui.app

import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.identity.TrustMethod
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.rules.ContactAlertSettings
import com.chmod777.itantra.rules.ContactSound
import com.chmod777.itantra.rules.DayWindow
import com.chmod777.itantra.service.SoundPlayer

/** One line in the list of contacts. Everything about the person is one tap further. */
@Composable
internal fun ContactRow(contact: TrustedContact, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 14.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Column(Modifier.weight(1f)) {
        Text(contact.localName, color = Ink.text, fontSize = 17.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        TrustLine(contact)
    }
    Text("\u2192", color = Ink.quiet, fontSize = 16.sp)
}

@Composable
private fun TrustLine(contact: TrustedContact) {
    val verified = contact.trustMethod == TrustMethod.QR_VERIFIED
    Text(verifiedWord(verified) + if (contact.realApp) "" else " · $APP_NOT_VERIFIED", color = if (verified) Ink.gold else Ink.quiet, fontSize = 13.sp)
}

/** Everything about one person, on one page. */
@Composable
internal fun ContactPage(
    contact: TrustedContact,
    sounds: ContactAlertSettings,
    onRename: (String) -> Unit,
    onMessage: () -> Unit,
    onCall: () -> Unit,
    onSounds: () -> Unit,
    onBlock: (alsoSos: Boolean) -> Unit,
    onDelete: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var name by rememberSaveable(contact.localName) { mutableStateOf(contact.localName) }
    var asking by rememberSaveable { mutableStateOf(Ask.NOTHING) }
    val focus = LocalFocusManager.current
    val changed = name.isNotBlank() && name.trim() != contact.localName
    fun save() {
        if (changed) onRename(name.trim())
        focus.clearFocus()
    }
    Column(modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding().imePadding()) {
        TopBar(title = "Contact", onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.surface).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it.take(32) },
                    singleLine = true,
                    textStyle = TextStyle(color = Ink.text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold),
                    cursorBrush = SolidColor(Ink.gold),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    modifier = Modifier.weight(1f).padding(vertical = 18.dp).semantics { contentDescription = "Name" }
                )
                if (changed) TextButton(onClick = { save() }) { Text("SAVE", color = Ink.gold, fontWeight = FontWeight.SemiBold) }
                else Icon(Icons.Rounded.Edit, contentDescription = null, tint = Ink.quiet, modifier = Modifier.padding(end = 10.dp).size(18.dp))
            }
            Spacer(Modifier.height(10.dp))
            TrustLine(contact)
            Text(
                if (contact.trustMethod == TrustMethod.QR_VERIFIED) "You scanned their code, so this is their phone."
                else "Added without scanning. Scan their code when you meet, to be sure that it is them.",
                color = Ink.muted, fontSize = 13.sp, lineHeight = 18.sp
            )
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigAction("Message", Icons.Rounded.Edit, onMessage, Modifier.weight(1f))
                BigAction("Talk live", Icons.Rounded.Call, onCall, Modifier.weight(1f))
            }
            Spacer(Modifier.height(20.dp))
            Line()
            LinkRow("Sound", soundsInWords(sounds), onSounds)
            Line()
            DangerRow("Block", "No messages from them, and no SOS if you like. You can undo it.") { asking = Ask.BLOCK }
            Line()
            DangerRow("Delete", "They leave your contacts.") { asking = Ask.DELETE }
            Spacer(Modifier.height(24.dp))
        }
    }
    when (asking) {
        Ask.NOTHING -> Unit
        Ask.BLOCK -> {
            var alsoSos by remember { mutableStateOf(true) }
            BlockDialog(contact.localName, onBlock = { asking = Ask.NOTHING; onBlock(alsoSos) }, onKeep = { asking = Ask.NOTHING }) {
                Spacer(Modifier.height(14.dp))
                AlsoBlockSos(alsoSos, contact.blockTagHex != null) { alsoSos = it }
            }
        }
        Ask.DELETE -> AlertDialog(
            onDismissRequest = { asking = Ask.NOTHING },
            containerColor = Ink.surfaceRaised,
            title = { Text("Delete ${contact.localName}?", color = Ink.text) },
            text = {
                Text(
                    "You will not be able to send them anything new, and they disappear from " +
                        "your contacts. A message you already sent is sealed and on its way: " +
                        "deleting them does not call it back, and they will still receive it. " +
                        "To write to each other again, one of you has to add the other again.",
                    color = Ink.body, fontSize = 15.sp, lineHeight = 21.sp
                )
            },
            confirmButton = { TextButton(onClick = { asking = Ask.NOTHING; onDelete() }) { Text("Delete", color = Ink.sosLight) } },
            dismissButton = { TextButton(onClick = { asking = Ask.NOTHING }) { Text("Keep", color = Ink.text) } }
        )
    }
}

private enum class Ask { NOTHING, BLOCK, DELETE }

@Composable
private fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))

@Composable
private fun DangerRow(title: String, about: String, onClick: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 18.dp)) {
    Text(title, color = Ink.sosLight, fontSize = 16.sp)
    Spacer(Modifier.height(2.dp))
    Text(about, color = Ink.muted, fontSize = 13.sp)
}

@Composable
private fun BigAction(label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier) = Column(
    modifier.clip(RoundedCornerShape(18.dp)).background(Ink.surfaceRaised).clickable(onClick = onClick).padding(vertical = 16.dp),
    horizontalAlignment = Alignment.CenterHorizontally
) {
    Icon(icon, contentDescription = null, tint = Ink.gold, modifier = Modifier.size(24.dp))
    Spacer(Modifier.height(8.dp))
    Text(label, color = Ink.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
}

private val SOUNDS = listOf(
    Triple(ContactSound.CHIME, "Small chime", ""),
    Triple(ContactSound.VIBRATE, "Vibrate", ""),
    Triple(ContactSound.READ_ALOUD, "Read aloud", "Spoken at once, whoever is near you."),
    Triple(ContactSound.RING, "Ring loudly", "Like a phone call, once."),
)

internal fun soundsInWords(settings: ContactAlertSettings): String {
    val alarm = when {
        settings.ringIfSerious && settings.priorityHours != null -> "Rings like an alarm at certain hours and if it sounds serious."
        settings.priorityHours != null -> "Rings like an alarm at certain hours."
        settings.ringIfSerious -> "Rings like an alarm if it sounds serious."
        else -> ""
    }
    return listOf(SOUNDS.first { it.first == settings.sound }.second + ".", alarm).filter { it.isNotEmpty() }.joinToString(" ")
}

/** What this phone does when one person writes. Tapping a sound plays it, also the one that is chosen already. */
@Composable
internal fun ContactSoundPage(
    name: String,
    settings: ContactAlertSettings,
    onChange: (ContactAlertSettings) -> Unit,
    onPreview: (ContactSound) -> Unit,
    onLeave: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    twelveHour: Boolean = twelveHourClock(),
    testRing: @Composable () -> Unit = { TestRingRow() },
) {
    val context = LocalContext.current
    DisposableEffect(Unit) { onDispose(onLeave) }
    var tried by remember { mutableStateOf<ContactSound?>(null) }
    Column(modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding()) {
        TopBar(title = "When $name writes", onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Tap a sound to choose it and to hear it.", color = Ink.muted, fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            Choice(SOUNDS, settings.sound, {
                tried = it
                onChange(settings.copy(sound = it))
                onPreview(it)
            })
            // Read aloud follows the media volume, so the silent switch does not matter to it.
            if (tried == ContactSound.CHIME || tried == ContactSound.RING) {
                val quiet = context.getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL
                if (quiet) Text("Your phone is on silent or vibrate, so you hear nothing now.", color = Ink.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(24.dp))
            Text("Ring like an alarm", color = Ink.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(2.dp))
            Text("Also in silent mode, in quiet hours and with the phone locked. It rings for a minute, up to five times, until you look.", color = Ink.muted, fontSize = 13.sp, lineHeight = 18.sp)
            Spacer(Modifier.height(10.dp))
            SwitchRow("If it sounds serious", "This phone looks for words like \"accident\" or \"hospital\". It can miss some.", settings.ringIfSerious) { onChange(settings.copy(ringIfSerious = it)) }
            Spacer(Modifier.height(8.dp))
            SwitchRow("At certain hours", "Every message in these hours.", settings.priorityHours != null) { on ->
                onChange(settings.copy(priorityHours = if (on) DayWindow(22 * 60, 7 * 60) else null))
            }
            settings.priorityHours?.let { hours -> HoursRow(hours, twelveHour) { onChange(settings.copy(priorityHours = it)) } }
            if (settings.ringIfSerious || settings.priorityHours != null) {
                if (SoundPlayer.totalSilence(context)) WarningStrip("This phone is in total silence now. $name's message cannot ring while it stays on.", Modifier.padding(top = 8.dp))
                else if (!canCoverTheScreen(context)) WarningStrip("It will ring, but not light up a locked screen. Allow that under Setup.", Modifier.padding(top = 8.dp))
                testRing()
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
