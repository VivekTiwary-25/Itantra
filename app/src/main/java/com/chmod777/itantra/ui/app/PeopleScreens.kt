package com.chmod777.itantra.ui.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chmod777.itantra.people.AddedPerson
import com.chmod777.itantra.people.BlockedPerson
import com.chmod777.itantra.people.PersonNearby
import com.chmod777.itantra.people.PersonRequest
import com.chmod777.itantra.people.PersonNearby.Asked
import com.chmod777.itantra.rules.RadioStatus
import com.chmod777.itantra.rules.SignalBand
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** Whether this person was scanned face to face. Always in words, beside the name. */
internal fun verifiedWord(verified: Boolean) = if (verified) "Verified" else "Not verified"

/** Says something about the app at the other end, and nothing about the person. */
internal const val APP_NOT_VERIFIED = "App not verified"

/**
 * One page for both ways of adding someone: this phone's code with a button to scan theirs, and the
 * people nearby. Names are only exchanged between phones that both have this page open.
 */
@Composable
internal fun AddPersonScreen(
    code: String?,
    radio: RadioStatus,
    onFixRadio: () -> Unit,
    requests: List<PersonRequest>,
    onAccept: (PersonRequest) -> Unit,
    onDecline: (PersonRequest) -> Unit,
    onBlock: (PersonRequest) -> Unit,
    nearby: List<PersonNearby>,
    onAsk: (PersonNearby) -> Unit,
    onScan: () -> Unit,
    /** True while the page is really in front of someone. */
    onVisible: (Boolean) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val lifecycle = (LocalContext.current.findActivity() as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onVisible(true)
            if (event == Lifecycle.Event.ON_PAUSE) onVisible(false)
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            onVisible(false)
        }
    }
    Column(modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding()) {
        TopBar(title = "Add someone", onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            radio.problem?.let { problem ->
                WarningStrip("$problem Nobody can be added until it is on.")
                TextButton(onClick = onFixRadio) { Text(radio.remedy.orEmpty(), color = Ink.gold, fontWeight = FontWeight.SemiBold) }
            }
            requests.forEach { request ->
                RequestCard(request, { onAccept(request) }, { onDecline(request) }, { onBlock(request) })
                Spacer(Modifier.height(12.dp))
            }
            QrBlock(code.orEmpty())
            Spacer(Modifier.height(12.dp))
            Text(
                "One of you scans the other. That adds both of you.",
                color = Ink.body, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(16.dp))
            PrimaryPill("Scan their code", onClick = onScan)

            Spacer(Modifier.height(28.dp))
            Text("People nearby", color = Ink.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            Text(
                if (nearby.isEmpty()) "Nobody with iTantra is in range yet."
                else "Tap someone to ask them. You see each other's names while both of you have this page open.",
                color = Ink.muted, fontSize = 14.sp, lineHeight = 20.sp
            )
            Spacer(Modifier.height(10.dp))
            nearby.forEach { NearbyRow(it, onAsk = { onAsk(it) }) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun NearbyRow(person: PersonNearby, onAsk: () -> Unit) {
    val canAsk = person.asked == Asked.NO || person.asked == Asked.NOT_REACHED
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Ink.surface)
            .clickable(enabled = canAsk, onClick = onAsk)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                person.name ?: "Someone nearby",
                color = if (person.name == null) Ink.muted else Ink.text, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                when (person.asked) {
                    Asked.NO -> when (person.signal) {
                        SignalBand.STRONG -> "Strong signal"
                        SignalBand.MEDIUM -> "Medium signal"
                        SignalBand.WEAK -> "Weak signal"
                        null -> "In range"
                    }
                    Asked.CONNECTING -> "Reaching their phone…"
                    Asked.WAITING -> "Asked. Waiting for their yes."
                    Asked.NOT_REACHED -> "Could not reach them. Tap to try again."
                },
                color = Ink.quiet, fontSize = 13.sp
            )
        }
        if (canAsk) Text("ASK", color = Ink.gold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun RequestCard(request: PersonRequest, onAccept: () -> Unit, onDecline: () -> Unit, onBlock: () -> Unit) =
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.surfaceRaised).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp)) {
        Text("${request.name} wants to message you", color = Ink.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text("Not verified" + if (request.realApp) "" else " · $APP_NOT_VERIFIED", color = Ink.muted, fontSize = 13.sp)
        if (request.sameNameAsContact) {
            Spacer(Modifier.height(6.dp))
            Text("You already have a contact with this name. This is a different phone or a new key, so ask them first.", color = Ink.sosLight, fontSize = 14.sp, lineHeight = 20.sp)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallPill("Accept", Ink.gold, Ink.onGold, onAccept, Modifier.weight(1f))
            SmallPill("No", Ink.surface, Ink.text, onDecline, Modifier.weight(1f))
        }
        TextButton(onClick = onBlock, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Block", color = Ink.sosLight, fontSize = 14.sp) }
    }

/** Shown on both phones the moment someone is added, over whatever is on the screen. */
@Composable
internal fun AddedCard(
    added: AddedPerson,
    onUndo: () -> Unit,
    onRename: (String) -> Unit,
    onRemoveOlder: (AddedPerson.Older) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var naming by remember(added.nodeIdHex) { mutableStateOf(false) }
    var name by remember(added.nodeIdHex) { mutableStateOf(added.name) }
    Column(
        modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .clayShadow(22.dp, elevation = 10.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Ink.surfaceRaised)
            .padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 6.dp)
    ) {
        Text(
            when {
                added.blocked -> "$name was not added"
                added.twoPhones -> "Two phones used your code"
                else -> "$name was added"
            },
            color = Ink.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(2.dp))
        Text(
            when {
                added.blocked -> "You blocked this person or their phone. To add them, unblock them first in Settings, under Blocked people."
                added.twoPhones -> "$name was added first, but may not be the person you met. They are now Not verified. If you are together, scan again."
                added.scanned -> "Verified. You met them in person."
                else -> "Not verified. Scan their code when you meet."
            },
            color = if (added.scanned) Ink.gold else Ink.muted, fontSize = 14.sp
        )
        added.older?.let { older ->
            Spacer(Modifier.height(8.dp))
            Text(
                if (older.samePhone) "This is the phone you know as ${older.name}, now with a new key. They probably installed iTantra again. Messages to the old entry will not reach them."
                else "You already have a contact called ${older.name}, with a different key. That entry was not changed.",
                color = Ink.body, fontSize = 14.sp, lineHeight = 20.sp
            )
            if (older.samePhone) TextButton(onClick = { onRemoveOlder(older) }) { Text("REMOVE THE OLD ENTRY", color = Ink.gold, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (!added.blocked) {
                TextButton(onClick = onUndo) { Text(if (added.twoPhones) "REMOVE" else "UNDO", color = Ink.sosLight, fontWeight = FontWeight.SemiBold) }
                TextButton(onClick = { naming = true }) { Text("EDIT NAME", color = Ink.text, fontWeight = FontWeight.SemiBold) }
            }
            TextButton(onClick = onClose) { Text("OK", color = Ink.gold, fontWeight = FontWeight.SemiBold) }
        }
    }
    if (naming) NameDialog("What do you call them?", name, onDone = { name = it; onRename(it); naming = false }, onCancel = { naming = false })
}

@Composable
internal fun NameDialog(title: String, current: String, onDone: (String) -> Unit, onCancel: () -> Unit) {
    var name by remember(current) { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Ink.surfaceRaised,
        title = { Text(title, color = Ink.text) },
        text = {
            BasicTextField(
                value = name,
                onValueChange = { name = it.take(32) },
                singleLine = true,
                textStyle = TextStyle(color = Ink.text, fontSize = 18.sp),
                cursorBrush = SolidColor(Ink.gold),
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink.inset).padding(14.dp)
            )
        },
        confirmButton = { TextButton(onClick = { onDone(name.trim()) }, enabled = name.isNotBlank()) { Text("Save", color = Ink.gold) } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = Ink.text) } }
    )
}

/** Everyone who is blocked, and what a block can and cannot do. */
@Composable
internal fun BlockedScreen(blocked: List<BlockedPerson>, onUnblock: (BlockedPerson) -> Unit, onSos: (BlockedPerson, Boolean) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) =
    Column(modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding()) {
        TopBar(title = "Blocked people", onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text(BLOCK_LIMITS, color = Ink.muted, fontSize = 14.sp, lineHeight = 20.sp)
            Spacer(Modifier.height(14.dp))
            if (blocked.isEmpty()) Text("Nobody is blocked.", color = Ink.quiet, fontSize = 16.sp)
            blocked.forEach { person ->
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(person.label, color = Ink.text, fontSize = 17.sp)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Since " + detailTime(person.sinceWallMs, System.currentTimeMillis()) +
                                if (person.tagHex == null) ". Their phone has not said yet how to recognise it. Until it does, their SOS can still reach you, and this ends if they reinstall." else "",
                            color = Ink.quiet, fontSize = 13.sp, lineHeight = 18.sp
                        )
                    }
                    TextButton(onClick = { onUnblock(person) }) { Text("UNBLOCK", color = Ink.gold, fontWeight = FontWeight.SemiBold) }
                }
                AlsoBlockSos(person.sos, person.tagHex != null) { onSos(person, it) }
                Spacer(Modifier.height(10.dp))
            }
        }
    }

internal const val BLOCK_LIMITS =
    "You get no messages from them, and they are not told. Their SOS still reaches other people. " +
        "A block holds when they restart their phone, clear the app or install it again. " +
        "It does not hold after a factory reset, or against a changed copy of the app."

@Composable
internal fun BlockDialog(name: String, onBlock: () -> Unit, onKeep: () -> Unit, more: @Composable () -> Unit = {}) = AlertDialog(
    onDismissRequest = onKeep,
    containerColor = Ink.surfaceRaised,
    title = { Text("Block $name?", color = Ink.text) },
    text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("$BLOCK_LIMITS You can undo it under Blocked people.", color = Ink.body, fontSize = 15.sp, lineHeight = 21.sp)
            more()
        }
    },
    confirmButton = { TextButton(onClick = onBlock) { Text("Block", color = Ink.sosLight) } },
    dismissButton = { TextButton(onClick = onKeep) { Text("Cancel", color = Ink.text) } }
)

/** [known]: their phone has said how to recognise it. Without that no SOS can be told to be theirs. */
@Composable
internal fun AlsoBlockSos(on: Boolean, known: Boolean, onChange: (Boolean) -> Unit) =
    SwitchRow(
        "Also block SOS",
        when {
            !on -> "SOS works both ways. Messages stay blocked."
            known -> "You do not get their SOS. Your own SOS can still reach them."
            else -> "Works once their phone has said how to recognise it. Until then SOS still goes both ways."
        },
        on, onChange = onChange
    )

/** The one silent line about strangers. */
@Composable
internal fun RequestsStrip(count: Int, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.surface).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Text(requestsLine(count), color = Ink.body, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
    Text("SEE", color = Ink.gold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
}

internal fun requestsLine(count: Int) = if (count == 1) "1 new person wants to message you" else "$count new people want to message you"

@Composable
private fun QrBlock(code: String) {
    val bitmap = remember(code) { if (code.isBlank()) null else qrBitmap(code) }
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Ink.surface).padding(vertical = 20.dp).height(270.dp),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap == null) Text("Making your code…", color = Ink.quiet, fontSize = 15.sp)
        else Image(bitmap.asImageBitmap(), contentDescription = "This phone's iTantra code", Modifier.size(270.dp))
    }
}

private fun qrBitmap(text: String, size: Int = 720): Bitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size) { if (matrix[it % size, it / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.RGB_565)
}
