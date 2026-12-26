package com.chmod777.itantra.ui.app

import com.chmod777.itantra.rules.RadioStatus
import com.chmod777.itantra.rules.SetupProgress
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.network.ItantraNetwork
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import speech.SpeechFiles
import speech.SpeechSetup

/**
 * The demo's Home, on the real engine.
 *
 * The orb drives [onStartRecording]/[onStopRecording] and then a real transcription, so the
 * demo's 950 ms "transcribing" beat is gone — the status line now reflects what the recognizer
 * is actually doing, and it takes as long as it takes.
 */
@Composable
internal fun HomeScreen(
    languageCode: String,
    unreadCount: Int,
    isTranscribing: Boolean,
    radio: RadioStatus,
    onLanguageSelected: (String) -> Unit,
    /** False when the microphone permission is missing: the take never starts. */
    onStartRecording: () -> Boolean,
    onStopRecording: () -> Unit,
    onPttReleased: () -> Unit,
    onHandsFree: () -> Unit,
    onWrite: () -> Unit,
    onLogs: () -> Unit,
    onFixRadio: () -> Unit,
    onSettings: () -> Unit,
    /** The button was held all the way. */
    onSendSos: () -> Unit,
    onOpenOwnSos: () -> Unit,
    /** True while this phone has an SOS of its own in the air. */
    sosInProgress: Boolean = false,
    /** How many people nearby are asking for help right now. */
    incomingSosCount: Int = 0,
    onOpenIncomingSos: () -> Unit = {},
    /** Strangers who asked to message this phone. */
    requestCount: Int = 0,
    onOpenRequests: () -> Unit = {},
    /** "Live with …", or null. */
    liveLine: String? = null,
    onOpenLive: () -> Unit = {},
    /** Alarms are wanted, and Android's total silence would swallow them. */
    totalSilence: Boolean = false,
    /** The phone had stopped iTantra. What Home says about it, or null. */
    stoppedLine: String? = null,
    /** Null once everything is set up and that has been said. */
    setup: SetupProgress? = null,
    onSetup: () -> Unit = {},
    onSetupDoneSeen: () -> Unit = {},
    onFixStopped: () -> Unit = {},
    onStoppedSeen: () -> Unit = {},
    /** Long-press on the wordmark. Null in a release build, where there is nothing to open. */
    onDeveloper: (() -> Unit)? = null,
    /** Why the last take produced nothing, or null. */
    captureError: CaptureError? = null,
    onCaptureErrorAction: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var showLanguages by remember { mutableStateOf(false) }
    val view = LocalView.current
    var held by remember { mutableStateOf(false) }

    val orb = when {
        isTranscribing -> OrbState.TRANSCRIBING
        held -> OrbState.HELD
        else -> OrbState.IDLE
    }
    val idle = orb == OrbState.IDLE

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Ink.night)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrandTitle(onLongPress = onDeveloper)
            Spacer(Modifier.weight(1f))
            if (setup != null) SetupRing(setup, onSetup)
            // Your code, your name and your contacts live behind this; it is the only way in,
            // now that the long-press belongs to the developer screen.
            Box(
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(50))
                    .clickable(enabled = idle, onClick = onSettings),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Outlined.AccountCircle,
                    contentDescription = "You and your contacts",
                    tint = Ink.muted,
                    modifier = Modifier.size(26.dp)
                )
            }
            Spacer(Modifier.width(6.dp))
            LanguageChip(
                label = uiLanguage(languageCode).englishName,
                enabled = idle,
                onClick = { showLanguages = true }
            )
        }

        Spacer(Modifier.weight(1f))
        TalkOrb(
            state = orb,
            diameter = 208.dp,
            modifier = Modifier.holdToTalk(
                enabled = !isTranscribing,
                onHoldStart = {
                    // Nothing happens without the microphone; the orb must not pretend otherwise.
                    if (onStartRecording()) {
                        held = true
                    }
                },
                onHoldEnd = { heldMillis ->
                    if (held) {
                        held = false
                        // Always stop: a tap too short to count still opened the mic.
                        onStopRecording()
                        if (heldMillis >= MIN_HOLD_MS) {
                            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                            onPttReleased()
                        }
                    }
                }
            )
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.Mic, contentDescription = null, tint = Ink.onGold, modifier = Modifier.size(44.dp))
                Spacer(Modifier.height(6.dp))
                Text("Hold to talk", color = Ink.onGold, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.height(40.dp))
        StatusLine(
            text = when (orb) {
                // Not before the microphone really hears: what is said earlier would be lost.
                OrbState.HELD -> if (CaptureSession.hearing) "Listening…" else "One moment…"
                OrbState.TRANSCRIBING -> "Transcribing…"
                else -> ""
            },
            color = if (orb == OrbState.HELD) Ink.gold else Ink.muted
        )
        if (captureError != null) {
            Spacer(Modifier.height(16.dp))
            CaptureErrorStrip(error = captureError, onAction = onCaptureErrorAction)
        }
        Spacer(Modifier.weight(1f))

        if (setup?.complete == true) {
            SetupDoneCard(onSetupDoneSeen)
            Spacer(Modifier.height(14.dp))
        }
        if (incomingSosCount > 0) {
            IncomingSosStrip(count = incomingSosCount, onClick = onOpenIncomingSos)
            Spacer(Modifier.height(14.dp))
        }
        if (liveLine != null) {
            LiveStrip(liveLine, onOpenLive)
            Spacer(Modifier.height(14.dp))
        }
        if (totalSilence) {
            WarningStrip("This phone is in total silence. No alarm can ring now, not even for an SOS or a priority person.")
            Spacer(Modifier.height(14.dp))
        }
        if (stoppedLine != null) {
            StoppedStrip(stoppedLine, onFixStopped, onStoppedSeen)
            Spacer(Modifier.height(14.dp))
        }
        SpeechFilesStrip()
        if (requestCount > 0) {
            RequestsStrip(requestCount, onOpenRequests)
            Spacer(Modifier.height(14.dp))
        }
        RadioStrip(radio, onFix = onFixRadio, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        HandsFreeTile(onClick = { if (idle) onHandsFree() }, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            BentoTile(Icons.Outlined.Create, "Write message", 0, onClick = { if (idle) onWrite() }, modifier = Modifier.weight(1f))
            BentoTile(Icons.AutoMirrored.Outlined.Chat, "Logs", unreadCount, onClick = { if (idle) onLogs() }, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))
        if (sosInProgress) OwnSosStrip(onClick = onOpenOwnSos) else HoldSosButton(onSend = onSendSos)
        Spacer(Modifier.height(20.dp))
    }

    if (showLanguages) {
        LanguageSheet(
            selectedCode = languageCode,
            onSelect = {
                onLanguageSelected(it)
                showLanguages = false
            },
            onDismiss = { showLanguages = false }
        )
    }
}

/** Only while the speech files are being unpacked after an installation, or when that did not work. */
@Composable
private fun SpeechFilesStrip() {
    val state by SpeechSetup.state.collectAsState()
    val text = when (val s = state) {
        is SpeechFiles.State.Copying -> "Getting speech ready: ${s.percent}%. This happens once. You can type and send an SOS already."
        is SpeechFiles.State.NoSpace -> "Speech in Indian languages needs ${s.needBytes / 1_000_000} MB of free space on this phone. Make some room, then open iTantra again."
        SpeechFiles.State.Failed -> "The speech files could not be unpacked. Close iTantra and open it again."
        else -> return
    }
    WarningStrip(text)
    Spacer(Modifier.height(14.dp))
}

@Composable
private fun OwnSosStrip(onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Ink.sos)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
        Text("Your SOS is on", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(2.dp))
        Text("Tap to see who was asked", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
    }
}

@Composable
private fun IncomingSosStrip(count: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Ink.sos)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (count == 1) "Someone nearby needs help" else "$count people nearby need help",
                color = Color.White,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text("Tap to see what they are asking for", color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp)
        }
    }
}

/** What is wrong, in words, or null when nothing is. */
internal val RadioStatus.problem: String?
    get() = when (this) {
        RadioStatus.OFF_BY_USER -> "iTantra is off."
        RadioStatus.NEEDS_PERMISSION -> "iTantra may not use Bluetooth yet."
        RadioStatus.WAITING_FOR_BLUETOOTH -> "Bluetooth is off."
        RadioStatus.ON -> null
    }

/** The button that puts it right. */
internal val RadioStatus.remedy: String?
    get() = when (this) {
        RadioStatus.OFF_BY_USER -> "TURN ON"
        RadioStatus.NEEDS_PERMISSION -> "ALLOW"
        RadioStatus.WAITING_FOR_BLUETOOTH -> "SWITCH ON"
        RadioStatus.ON -> null
    }

/**
 * Whether other phones can be reached, and how many are connected. The count is the honest answer
 * to "is this actually working?", which is the first thing anyone asks of a radio without bars.
 */
@Composable
internal fun StoppedStrip(text: String, onFix: () -> Unit, onSeen: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.sosSurface).padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
        Text(text, color = Ink.body, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(end = 8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            for ((label, action) in listOf("NOT NOW" to onSeen, "FIX THIS" to onFix)) {
                Text(
                    label,
                    color = if (action === onFix) Ink.gold else Ink.muted,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.6.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = action).padding(horizontal = 14.dp, vertical = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun RadioStrip(status: RadioStatus, onFix: () -> Unit, modifier: Modifier = Modifier) {
    val nearby by ItantraNetwork.nearbyLinkCount.collectAsState(initial = 0)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (status == RadioStatus.ON) Ink.surface else Ink.sosSurface)
            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(if (status != RadioStatus.ON) Ink.sos else if (nearby > 0) Ink.gold else Ink.quiet))
        Spacer(Modifier.width(11.dp))
        Text(
            status.problem ?: when (nearby) {
                0 -> "On · no phones connected yet"
                1 -> "On · 1 phone connected"
                else -> "On · $nearby phones connected"
            },
            color = Ink.body,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).padding(vertical = 7.dp)
        )
        status.remedy?.let { label ->
            Text(
                label,
                color = Ink.gold,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .clickable(onClick = onFix)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            )
        }
    }
}

/**
 * "iTantra" wordmark. In a debug build a ~1 s long-press opens the old developer screen, which
 * is what keeps the Legacy RFCOMM switch and the Net Lab reachable from the phone until the
 * Settings screen lands. Replaces the demo's long-press onto the director console.
 */
@Composable
private fun BrandTitle(onLongPress: (() -> Unit)?) {
    val view = LocalView.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(vertical = 8.dp)
            .then(
                if (onLongPress == null) Modifier else Modifier.pointerInput(Unit) {
                    detectTapGestures(onPress = {
                        val releasedEarly = withTimeoutOrNull(900) { tryAwaitRelease() }
                        if (releasedEarly == null) {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            onLongPress()
                        }
                    })
                }
            )
    ) {
        Box(
            Modifier
                .size(12.dp)
                .clip(RoundedCornerShape(50))
                .background(Brush.radialGradient(listOf(Ink.goldLight, Ink.gold, Ink.goldDark)))
        )
        Spacer(Modifier.width(10.dp))
        Text("iTantra", color = Ink.text, fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp)
    }
}

@Composable
private fun LanguageChip(label: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Ink.surface)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.Language, contentDescription = null, tint = Ink.muted, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(7.dp))
        Text(label, color = Ink.text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Change message language", tint = Ink.muted, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun BentoTile(
    icon: ImageVector,
    label: String,
    badge: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else 1f, spring(stiffness = Spring.StiffnessMedium), label = "bento")
    Row(
        modifier = modifier
            .height(64.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clayShadow(20.dp, elevation = 7.dp)
            .clip(RoundedCornerShape(20.dp))
            .drawBehind {
                drawRect(Brush.verticalGradient(listOf(Ink.surfaceRaised, Ink.surface)))
                drawRoundRect(Color.White.copy(alpha = 0.05f), style = Stroke(1.dp.toPx()), cornerRadius = CornerRadius(20.dp.toPx()))
            }
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = Ink.text, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, color = Ink.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, modifier = Modifier.weight(1f))
        if (badge > 0) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Ink.gold)
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(badge.toString(), color = Ink.onGold, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Matte, fully opaque "Message language" sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LanguageSheet(selectedCode: String, onSelect: (String) -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Ink.surface,
        scrimColor = Color.Black.copy(alpha = 0.55f),
        dragHandle = { SheetHandle() },
    ) {
        Text(
            "Message language",
            color = Ink.text,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 24.dp, bottom = 8.dp)
        )
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            items(UI_LANGUAGES, key = { it.code }) { language ->
                val selected = language.code == selectedCode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch {
                                sheetState.hide()
                                onSelect(language.code)
                            }
                        }
                        .padding(horizontal = 24.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        language.englishName,
                        color = if (selected) Ink.text else Ink.body,
                        fontSize = 17.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                    )
                    language.nativeName?.let {
                        Text("  ·  $it", color = Ink.muted, fontSize = 17.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    if (selected) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = Ink.gold, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
fun SheetHandle() {
    Box(
        Modifier
            .padding(top = 10.dp, bottom = 14.dp)
            .size(width = 36.dp, height = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(Ink.line)
    )
}
