package com.chmod777.itantra.ui.app

import android.os.SystemClock
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.protocol.SosCategory
import com.chmod777.itantra.rules.HelpState
import com.chmod777.itantra.rules.PlanConfig
import com.chmod777.itantra.rules.RadioStatus
import com.chmod777.itantra.rules.SignalBand
import com.chmod777.itantra.rules.foldUnproven
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.sos.HelperPromise
import com.chmod777.itantra.sos.IncomingSos
import com.chmod777.itantra.sos.OutgoingSosState
import com.chmod777.itantra.sos.SavedSos
import com.chmod777.itantra.sos.SosChatLine
import com.chmod777.itantra.sos.SosTrustState
import kotlinx.coroutines.delay

/**
 * While nobody is coming. The SOS is already out when this opens, so everything here is optional:
 * a person who cannot use the screen is being helped all the same. It never promises help, it only
 * says how many phones were really asked.
 */
@Composable
internal fun SosAskingScreen(
    state: OutgoingSosState,
    radio: RadioStatus,
    onFixRadio: () -> Unit,
    words: String,
    onWordsChange: (String) -> Unit,
    /** The words so far, after a short pause. */
    onSay: (String, SosCategory?) -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: (Long) -> Unit,
    listening: Boolean,
    onAskLoudly: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val said by rememberUpdatedState(onSay)
    LaunchedEffect(words) {
        delay(PAUSE_MS)
        if (words.trim() != state.words.text) said(words.trim(), state.words.category)
    }
    var ending by remember { mutableStateOf(false) }
    Column(
        modifier
            .fillMaxSize()
            .background(Ink.night)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            SosPulse(moving = !state.quiet, modifier = Modifier.padding(top = 12.dp))
            Text(
                when {
                    radio != RadioStatus.ON -> "Your SOS cannot go out yet"
                    state.quiet -> "Still asking quietly"
                    state.askedCount == 0 -> "Looking for phones nearby"
                    state.askedCount == 1 -> "1 phone nearby was asked"
                    else -> "${state.askedCount} phones nearby were asked"
                },
                color = Ink.sosLight,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                when {
                    radio == RadioStatus.WAITING_FOR_BLUETOOTH -> "Bluetooth is off. Switch it on and your SOS goes out by itself."
                    radio != RadioStatus.ON -> "iTantra may not use Bluetooth yet."
                    state.helper == HelperPromise.State.LATE -> "Your helper is taking very long. Asking others too."
                    state.help == HelpState.OUT_OF_CONTACT -> "Your helper is out of contact. Asking others too."
                    state.quiet -> "Phones that come near can still see it."
                    else -> "Nobody has answered yet. It keeps asking."
                },
                color = Ink.body,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                textAlign = TextAlign.Center
            )
            if (radio != RadioStatus.ON) {
                Spacer(Modifier.height(14.dp))
                PrimaryPill(if (radio == RadioStatus.WAITING_FOR_BLUETOOTH) "Switch Bluetooth on" else "Allow", onClick = onFixRadio)
            } else if (state.quiet) {
                Spacer(Modifier.height(14.dp))
                PrimaryPill("Try again loudly", onClick = onAskLoudly)
            }

            Spacer(Modifier.height(26.dp))
            Text("If you can, say what happened", color = Ink.text, fontSize = 17.sp, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            SosCategory.entries.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { category ->
                        val chosen = state.words.category == category
                        Box(
                            Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (chosen) Ink.sos else Ink.surface)
                                .clickable { onSay(words.trim(), if (chosen) null else category) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(category.label, color = if (chosen) Color.White else Ink.body, fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 2)
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            WordsRow(words, onWordsChange, "Type, or hold the microphone", onHoldStart, onHoldEnd, listening)
            Spacer(Modifier.height(12.dp))
        }
        PrimaryPill(
            label = "Cancel SOS",
            color = Ink.surfaceRaised,
            contentColor = Ink.text,
            onClick = { ending = true },
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
        )
    }
    if (ending) EndSosDialog(onEnd = onCancel, onKeep = { ending = false })
}

private const val PAUSE_MS = 1_200L

@Composable
private fun EndSosDialog(onEnd: () -> Unit, onKeep: () -> Unit) = AlertDialog(
    onDismissRequest = onKeep,
    containerColor = Ink.surfaceRaised,
    title = { Text("End your SOS?", color = Ink.text) },
    text = { Text("Everyone who was asked is told that you no longer need help.", color = Ink.body, fontSize = 15.sp) },
    confirmButton = { TextButton(onClick = onEnd) { Text("End it", color = Ink.sosLight) } },
    dismissButton = { TextButton(onClick = onKeep) { Text("Keep asking", color = Ink.text) } }
)

/** Text, with a microphone to hold beside it. What was heard is added to the text. */
@Composable
private fun WordsRow(
    text: String,
    onChange: (String) -> Unit,
    hint: String,
    onHoldStart: () -> Unit,
    onHoldEnd: (Long) -> Unit,
    listening: Boolean,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) = Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Box(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(24.dp))
            .background(Ink.surface)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        BasicTextField(
            value = text,
            onValueChange = onChange,
            textStyle = TextStyle(color = Ink.text, fontSize = 17.sp),
            cursorBrush = SolidColor(Ink.sosLight),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 5,
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                if (text.isEmpty()) Text(if (listening) "Listening…" else hint, color = Ink.quiet, fontSize = 17.sp)
                inner()
            }
        )
    }
    Spacer(Modifier.width(10.dp))
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(50))
            .background(if (listening) Ink.gold else Ink.surfaceRaised)
            .holdToTalk(enabled = true, onHoldStart = onHoldStart, onHoldEnd = onHoldEnd),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Rounded.Mic, contentDescription = "Hold to speak", tint = if (listening) Ink.onGold else Ink.text, modifier = Modifier.size(22.dp))
    }
    trailing()
}

@Composable
private fun SosPulse(moving: Boolean, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "sos pulse")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600), RepeatMode.Restart),
        label = "sos pulse progress"
    )
    Box(modifier.size(170.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val maxRadius = size.minDimension / 2
            if (moving) listOf(progress, (progress + 0.5f) % 1f).forEach { p ->
                drawCircle(
                    color = Ink.sos.copy(alpha = (1f - p) * 0.5f),
                    radius = maxRadius * (0.35f + p * 0.65f)
                )
            }
            drawCircle(color = Ink.sos, radius = maxRadius * 0.3f)
        }
    }
}

/**
 * The chat with whoever answered, and above it the thing that decides whether to believe them.
 *
 * The six digits come from [OutgoingSosState.shortAuthString] / [IncomingSos.shortAuthString],
 * which the engine derives from the live Noise handshake hash bound to this incident. They are
 * printed exactly as given and never re-derived here. The screen shows no code at all when the
 * engine has none, rather than a placeholder that could be mistaken for one.
 *
 * Confirming only changes a label. The chat works either way: this tells you whether to trust
 * the line, it does not hold back help while you decide.
 */
@Composable
internal fun SosChatScreen(
    title: String,
    trust: SosTrustState?,
    shortAuthString: String?,
    lines: List<SosChatLine>,
    draft: String,
    onDraftChange: (String) -> Unit,
    onSend: () -> Unit,
    onMarkVerified: () -> Unit,
    onBack: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: (Long) -> Unit,
    listening: Boolean,
    /** Only ever by a tap. Read aloud by itself, a line could give away someone who is hiding. */
    onPlay: (SosChatLine) -> Unit,
    modifier: Modifier = Modifier,
    /** False once it is over. The chat stays readable for ever. */
    canWrite: Boolean = true,
    /** Null when there is nothing to say about it. */
    realApp: Boolean? = null,
    actions: @Composable () -> Unit = {},
) {
    val verified = trust == SosTrustState.NEARBY_DEVICE_VERIFIED
    Column(
        modifier
            .fillMaxSize()
            .background(Ink.night)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        TopBar(title = title, onBack = onBack)
        if (canWrite) Text(
            (if (verified) "Checked in person" else trust?.label ?: "Connected · not yet checked") + if (realApp == false) " · $APP_NOT_VERIFIED" else "",
            color = if (verified) Ink.gold else Ink.muted,
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
        )
        actions()

        if (canWrite && !verified && shortAuthString != null) {
            SasBlock(code = shortAuthString, onMarkVerified = onMarkVerified)
        }

        val listState = rememberLazyListState()
        LaunchedEffect(lines.size) { if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex) }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(lines) { line -> ChatBubble(line) { onPlay(line) } }
        }

        if (canWrite) WordsRow(
            draft, onDraftChange, "Write to them", onHoldStart, onHoldEnd, listening,
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (draft.isBlank()) Ink.surfaceRaised else Ink.sos)
                    .clickable(enabled = draft.isNotBlank(), onClick = onSend),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "Send",
                    tint = if (draft.isBlank()) Ink.quiet else Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

/** For the person who asked. Only they can say that help arrived, and only they can end the SOS. */
@Composable
internal fun AskerActions(helperHere: Boolean, comingSinceMs: Long?, onHelperHere: () -> Unit, onAskOthers: () -> Unit, onEnd: () -> Unit) {
    var ending by remember { mutableStateOf(false) }
    val now by produceState(SystemClock.elapsedRealtime(), comingSinceMs) {
        while (true) {
            value = SystemClock.elapsedRealtime()
            delay(5_000)
        }
    }
    if (!helperHere && comingSinceMs != null && now - comingSinceMs >= PlanConfig.DEFAULT.offerOthersMs) {
        Notice("They have not arrived yet. You can ask other people. This helper is then let go.")
        ActionRow { SmallPill("Ask other people", Ink.sos, Color.White, onAskOthers, Modifier.weight(1f)) }
    }
    ActionRow {
        if (!helperHere) SmallPill("Helper is here", Ink.gold, Ink.onGold, onHelperHere, Modifier.weight(1f))
        SmallPill("End SOS", Ink.surfaceRaised, Ink.text, { ending = true }, Modifier.weight(1f))
    }
    if (ending) EndSosDialog(onEnd = onEnd, onKeep = { ending = false })
}

/** For the helper. The question appears when their time is up, and one tap answers it. */
@Composable
internal fun HelperActions(offer: IncomingSos, onStillGoing: () -> Unit, onCannotGo: () -> Unit) {
    val due = offer.stillGoingDueAtMs
    val now by produceState(SystemClock.elapsedRealtime(), due) {
        while (due != null) {
            value = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    when (offer.phase) {
        IncomingSos.Phase.ACTIVE -> {
            val ask = due != null && now >= due
            if (ask) {
                Text(
                    "Still going? Without an answer, someone else will be asked.",
                    color = Ink.text,
                    fontSize = 16.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                )
            }
            ActionRow {
                if (ask) SmallPill("Still going", Ink.gold, Ink.onGold, onStillGoing, Modifier.weight(1f))
                SmallPill(if (due == null) "I'm leaving" else "I can't go", Ink.surfaceRaised, Ink.text, onCannotGo, Modifier.weight(1f))
            }
        }
        IncomingSos.Phase.ENDED -> Notice("They ended this SOS.")
        IncomingSos.Phase.OFFERED -> Notice(
            if (offer.canAccept) "No answer came in time, so others are being asked. You can accept again from the list."
            else "Someone else is helping now."
        )
        IncomingSos.Phase.ACCEPTED_WAITING -> Notice("Reaching their phone…")
        IncomingSos.Phase.LOST -> Notice("Their phone has not been heard for a long time.")
        else -> Unit
    }
}

@Composable
private fun Notice(text: String) =
    Text(text, color = Ink.body, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp))

@Composable
private fun ActionRow(content: @Composable RowScope.() -> Unit) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    content = content
)

@Composable
internal fun SmallPill(label: String, color: Color, contentColor: Color, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(50))
            .background(color)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = contentColor, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SasBlock(code: String, onMarkVerified: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Ink.surface)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Say this out loud. It must match on both phones.",
            color = Ink.body,
            fontSize = 14.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(12.dp))
        Text(
            spaced(code),
            color = Ink.text,
            fontSize = 30.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 2.sp
        )
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onMarkVerified) {
            Text("CODES MATCH IN PERSON", color = Ink.gold, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 482917 reads better as 482 917; the digits and their order are untouched. */
private fun spaced(code: String): String =
    if (code.length == 6) code.substring(0, 3) + "  " + code.substring(3) else code

@Composable
private fun ChatBubble(line: SosChatLine, onPlay: () -> Unit) {
    val mine = line.fromMe
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start
    ) {
        Row(
            Modifier
                .weight(1f, fill = false)
                .clip(RoundedCornerShape(18.dp))
                .background(if (mine) Ink.sosSurface else Ink.surface)
                .padding(start = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(line.text, color = Ink.text, fontSize = 16.sp, lineHeight = 22.sp, modifier = Modifier.weight(1f, fill = false).padding(vertical = 10.dp))
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(50)).clickable(onClick = onPlay), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = "Play", tint = Ink.gold, modifier = Modifier.size(24.dp))
            }
        }
    }
}

/**
 * Everyone nearby who asked for help, in the order the engine puts them: whoever has nobody comes
 * first. Their words are shown as they are and change nothing about the order.
 */
@Composable
internal fun IncomingSosScreen(
    offers: List<IncomingSos>,
    muted: Boolean,
    onMute: () -> Unit,
    onUnmute: () -> Unit,
    /** Returns why it was not possible, or null. */
    onAccept: (IncomingSos) -> String?,
    onDecline: (IncomingSos) -> Unit,
    onOpen: (IncomingSos) -> Unit,
    /** False when only this one SOS could be hidden. */
    onBlock: (IncomingSos) -> Boolean,
    onHistory: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val open = offers.filter { it.isOpen }
    var showAll by remember { mutableStateOf(false) }
    val rules = PlanConfig.DEFAULT
    // Nobody is dropped. The one this phone is helping always shows.
    val (shown, folded) = if (!rules.passEnforcement || showAll) open to 0
        else foldUnproven(open, rules.unprovenShown) { it.realApp || it.phase != IncomingSos.Phase.OFFERED }
    var problem by remember { mutableStateOf<String?>(null) }
    var blocking by remember { mutableStateOf<IncomingSos?>(null) }
    var isMuted by remember(muted) { mutableStateOf(muted) }
    Column(
        modifier
            .fillMaxSize()
            .background(Ink.night)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopBar(title = "Help needed nearby", onBack = onBack)
        problem?.let { WarningStrip(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (open.isEmpty()) item {
                Text(
                    "No one nearby is asking for help.",
                    color = Ink.quiet, fontSize = 16.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 60.dp)
                )
            }
            items(shown, key = { it.sosIdHex }) { offer ->
                OfferCard(offer, onAccept = { problem = onAccept(offer) }, onDecline = { onDecline(offer) }, onOpen = { onOpen(offer) }, onBlock = { blocking = offer })
            }
            if (folded > 0) item {
                Text(
                    "$folded more from apps that are not verified. Tap to show them.", color = Ink.muted, fontSize = 15.sp,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.surface).clickable { showAll = true }.padding(16.dp)
                )
            }
        }
        ActionRow {
            SmallPill(
                if (isMuted) "Sound on again" else "Mute all SOS for 1 hour", Ink.surfaceRaised, Ink.text,
                { if (isMuted) onUnmute() else onMute(); isMuted = !isMuted }, Modifier.weight(1.4f)
            )
            SmallPill("Past chats", Ink.surfaceRaised, Ink.text, onHistory, Modifier.weight(1f))
        }
    }
    blocking?.let { offer ->
        BlockDialog(
            "this person",
            onBlock = {
                problem = if (onBlock(offer)) null else "This SOS is hidden. Their phone gave nothing to recognise it by, so a new SOS from them can still appear."
                blocking = null
            },
            onKeep = { blocking = null }
        ) {
            Spacer(Modifier.height(10.dp))
            Text("You do not get their SOS any more either. You can change that there too.", color = Ink.body, fontSize = 15.sp, lineHeight = 21.sp)
        }
    }
}

@Composable
private fun OfferCard(offer: IncomingSos, onAccept: () -> Unit, onDecline: () -> Unit, onOpen: () -> Unit, onBlock: () -> Unit) {
    val active = offer.phase == IncomingSos.Phase.ACTIVE
    val now by produceState(SystemClock.elapsedRealtime()) {
        while (true) {
            delay(10_000)
            value = SystemClock.elapsedRealtime()
        }
    }
    val minutes = (now - offer.startedAtMs).coerceAtLeast(0) / 60_000
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Ink.surface)
            .clickable(enabled = active, onClick = onOpen)
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(50)).background(if (offer.canAccept) Ink.sos else Ink.quiet))
            Spacer(Modifier.width(10.dp))
            Text(offer.words.category?.label ?: "Someone needs help", color = Ink.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(if (minutes == 0L) "Just now" else "$minutes min", color = Ink.quiet, fontSize = 13.sp)
        }
        Spacer(Modifier.height(8.dp))
        val silent = offer.words.text.isBlank()
        Text(
            if (silent) AlertCenter.NOT_SPOKEN else offer.words.text,
            color = if (silent) Ink.muted else Ink.body, fontSize = 16.sp, lineHeight = 22.sp
        )
        Spacer(Modifier.height(8.dp))
        Text(
            when (offer.signal) {
                SignalBand.STRONG -> "Strong signal"
                SignalBand.MEDIUM -> "Medium signal"
                SignalBand.WEAK -> "Weak signal"
                null -> "Out of range now"
            } + " · " + when (offer.help) {
                HelpState.NOBODY -> "nobody is coming yet"
                HelpState.OUT_OF_CONTACT -> "their helper may not make it"
                HelpState.COMING -> if (active) "you are on the way" else "someone is coming"
                HelpState.HERE -> if (active) "you are there" else "someone is there"
            },
            color = Ink.muted,
            fontSize = 13.sp
        )
        if (!offer.realApp) Text(APP_NOT_VERIFIED, color = Ink.quiet, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
        if (offer.couldNotReach) Meta("Your answer did not reach their phone. You can try again.", Ink.sosLight)
        when (offer.phase) {
            IncomingSos.Phase.OFFERED, IncomingSos.Phase.DECLINED -> if (offer.canAccept) {
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmallPill("I can help", Ink.sos, Color.White, onAccept, Modifier.weight(1f))
                    if (offer.phase == IncomingSos.Phase.OFFERED) SmallPill("I can't", Ink.surfaceRaised, Ink.body, onDecline, Modifier.weight(1f))
                }
            }
            IncomingSos.Phase.ACCEPTED_WAITING -> Meta("Reaching their phone…", Ink.muted)
            IncomingSos.Phase.ACTIVE -> Meta("Open the conversation", Ink.gold)
            IncomingSos.Phase.ENDED, IncomingSos.Phase.LOST -> Unit
        }
        if (!active) TextButton(onClick = onBlock, modifier = Modifier.align(Alignment.End)) { Text("Block", color = Ink.quiet, fontSize = 14.sp) }
    }
}

/** Every SOS conversation this phone has had, on either side. There is nothing here to delete. */
@Composable
internal fun SosHistoryScreen(past: List<SavedSos>, onOpen: (SavedSos) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding()) {
        TopBar(title = "Past SOS chats", onBack = onBack)
        if (past.isEmpty()) {
            Text("There are none yet.", color = Ink.quiet, fontSize = 16.sp, modifier = Modifier.padding(20.dp))
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(past, key = { it.sosIdHex }) { sos ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.surface).clickable { onOpen(sos) }.padding(16.dp)
                ) {
                    Text(if (sos.mine) "Your SOS" else "You helped someone", color = Ink.text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(3.dp))
                    Text(sos.lines.last().text, color = Ink.body, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(3.dp))
                    Text(detailTime(sos.startedWallMs, System.currentTimeMillis()), color = Ink.quiet, fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun Meta(text: String, color: Color) {
    Text(text, color = color, fontSize = 14.sp, modifier = Modifier.padding(top = 12.dp))
}
