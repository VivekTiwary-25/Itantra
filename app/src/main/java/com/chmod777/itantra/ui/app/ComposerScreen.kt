package com.chmod777.itantra.ui.app

import com.chmod777.itantra.rules.RadioStatus
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import com.chmod777.itantra.rules.TextCursor
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chmod777.itantra.network.RecipientOption
import com.chmod777.itantra.voice.DictationSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The demo's composer, on the real engine.
 *
 * It holds no message state of its own. The draft, the chosen contact and the sending
 * flags belong to AppState, so a transcription arriving from Home, a rotation, or a detour to add
 * a contact all leave the message where it was. What is local here is only what nobody else
 * needs: the discard dialog, the contact sheet and the send overlay.
 *
 * Send hands the text to the engine and waits. Nothing navigates until [sentToken] moves, which
 * the caller does once per bundle that really reached the queue; a failure arrives as
 * [sendError] and leaves the person on the draft they wrote.
 */
@Composable
internal fun ComposerScreen(
    draft: String,
    onDraftChange: (String) -> Unit,
    /** Opens the microphone, or says why it can not. The words replace the range, or go in at the cursor when it is empty. */
    onDictate: (IntRange) -> Unit,
    recipients: List<RecipientOption>,
    selectedRecipientHex: String?,
    onSelectRecipient: (String) -> Unit,
    radio: RadioStatus,
    onFixRadio: () -> Unit,
    isSending: Boolean,
    sendError: String?,
    onDismissError: () -> Unit,
    sentToken: Int,
    onSend: () -> Unit,
    onSent: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmDiscard by remember { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    // Saveable, so a rotation mid-overlay cannot swallow onSent and strand the person here.
    var playing by rememberSaveable { mutableStateOf(false) }
    var seenToken by rememberSaveable { mutableStateOf(sentToken) }
    var sentLabel by rememberSaveable { mutableStateOf("Sent") }

    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val accent = Ink.gold
    // A contact removed since it was chosen should read as "none chosen", not as a stale name.
    val recipient = recipients.firstOrNull { it.nodeIdHex == selectedRecipientHex }
    // Send was tapped while the last words were still being turned into text.
    var sendWhenDone by remember { mutableStateOf(false) }
    val listening = DictationSession.listening
    val canSend = (draft.isNotBlank() || listening) && !isSending && !playing && !sendWhenDone

    // The cursor lives here and the text lives in the caller, so the two are kept in step both
    // ways. Dictated words leave the cursor right after them, or where the user has just put it;
    // when the person types, the caller's value is already equal and nothing is reset.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(draft, TextRange(draft.length)))
    }
    var editing by remember { mutableStateOf(false) }
    if (field.text != draft) {
        val cursor = if (!editing && DictationSession.active && DictationSession.text == draft) TextRange(DictationSession.cursor)
        else TextRange(TextCursor.follow(field.text, draft, field.selection.start), TextCursor.follow(field.text, draft, field.selection.end))
        field = TextFieldValue(draft, cursor)
    }

    LaunchedEffect(sentToken) {
        if (sentToken != seenToken) {
            seenToken = sentToken
            playing = true
        }
    }

    val attemptBack: () -> Unit = {
        when {
            isSending || playing -> {}
            draft.isNotBlank() -> confirmDiscard = true
            else -> onBack()
        }
        Unit
    }
    BackHandler(onBack = attemptBack)

    LaunchedEffect(Unit) {
        // Opened from Write with nothing in it: the keyboard is the next thing the person wants.
        if (draft.isBlank()) {
            delay(280)
            if (DictationSession.active) return@LaunchedEffect
            focus.requestFocus()
            keyboard?.show()
        }
    }

    val focusManager = LocalFocusManager.current
    val send: () -> Unit = {
        if (recipient == null) {
            pickerOpen = true
        } else {
            sentLabel = "Sent to ${recipient.name}"
            onSend()
        }
        Unit
    }

    // What was dictated so far, until the user changes it.
    LaunchedEffect(DictationSession.changes) {
        if (DictationSession.active && DictationSession.text != draft) onDraftChange(DictationSession.text)
    }
    var sendsIn by remember { mutableStateOf<Int?>(null) }
    val interrupted = pickerOpen || confirmDiscard || isSending || playing || sendWhenDone
    LaunchedEffect(DictationSession.changes, recipient?.nodeIdHex, interrupted) {
        if (!interrupted) DictationSession.receiverChosen()
        while (true) {
            val left = if (interrupted) null else DictationSession.sendsInMs(recipient != null)
            sendsIn = left?.let { ((it + 999) / 1_000).toInt() }
            if (left == null) break
            if (left == 0L) {
                DictationSession.touch()
                send()
                break
            }
            delay(100)
        }
    }
    LaunchedEffect(sendWhenDone, DictationSession.working) {
        if (!sendWhenDone) return@LaunchedEffect
        // The microphone hands over its last piece just after it closes.
        delay(60)
        if (DictationSession.working > 0) return@LaunchedEffect
        sendWhenDone = false
        if (DictationSession.active) onDraftChange(DictationSession.text)
        if (DictationSession.active && DictationSession.text.isBlank()) {
            DictationSession.error = CaptureError.NOTHING_HEARD
            return@LaunchedEffect
        }
        send()
    }
    LaunchedEffect(playing) { if (playing) DictationSession.clear() }
    // Out of sight nothing listens and nothing goes out by itself.
    val lifecycle = (LocalContext.current.findActivity() as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && DictationSession.active) DictationSession.touch() }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }

    Box(modifier.fillMaxSize().background(Ink.night)) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            TopBar(title = "New message", onBack = attemptBack)

            Column(Modifier.padding(horizontal = 20.dp)) {
                AnimatedVisibility(
                    visible = radio != RadioStatus.ON,
                    enter = fadeIn(tween(160)) + expandVertically(tween(220)),
                    exit = fadeOut(tween(120)) + shrinkVertically(tween(220))
                ) {
                    NoticeStrip(
                        text = "${radio.problem.orEmpty()} Your message waits and goes out by itself afterwards.",
                        action = radio.remedy.orEmpty(),
                        onAction = onFixRadio,
                        modifier = Modifier.padding(bottom = 14.dp)
                    )
                }
                Text("Private · only the person you choose can read it", color = Ink.muted, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp))
                RecipientLine(
                    name = recipient?.name,
                    onClick = { keyboard?.hide(); pickerOpen = true }
                )
            }

            MessageEditor(
                field = field,
                onChange = {
                    field = it
                    if (it.text != draft) {
                        DictationSession.edited(it.text)
                        onDraftChange(it.text)
                    }
                },
                hint = if (listening) "Say your message…" else "Write your message…",
                modifier = Modifier.weight(1f).padding(horizontal = 24.dp, vertical = 12.dp),
                fieldModifier = Modifier.focusRequester(focus).onFocusChanged {
                    editing = it.isFocused
                    if (it.isFocused) DictationSession.touch()
                }
            )

            // The last message is kept while the strip animates out, so it does not collapse empty.
            val shownError = rememberLastNonNull(sendError)
            AnimatedVisibility(
                visible = sendError != null,
                enter = fadeIn(tween(160)) + expandVertically(tween(220)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(220))
            ) {
                NoticeStrip(
                    text = shownError.orEmpty(),
                    action = "TRY AGAIN",
                    onAction = onDismissError,
                    modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp)
                )
            }

            DictationSession.error?.let { problem ->
                CaptureErrorStrip(problem, onAction = { DictationSession.error = null }, modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp))
            }
            DictationLine(
                sendsIn = sendsIn,
                to = recipient?.name,
                onDictate = {
                    // Read first: letting go of the text also lets go of what is selected in it.
                    val selection = field.selection.min until field.selection.max
                    keyboard?.hide()
                    focusManager.clearFocus()
                    if (listening) DictationSession.touch() else onDictate(selection)
                },
                onKeep = DictationSession::touch,
                modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp)
            )

            val sendColor by animateColorAsState(accent, tween(220), label = "send color")
            PrimaryPill(
                label = if (sendWhenDone) "One moment…" else "Send",
                icon = Icons.AutoMirrored.Rounded.Send,
                color = sendColor,
                contentColor = Ink.onGold,
                enabled = canSend,
                onClick = {
                    keyboard?.hide()
                    if (listening || DictationSession.working > 0) {
                        DictationSession.touch()
                        DictationSession.stop()
                        sendWhenDone = true
                    } else {
                        send()
                    }
                },
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp)
            )
        }

        if (playing) {
            SendOverlay(mode = MessageMode.NORMAL, label = sentLabel, onFinished = onSent)
        }
    }

    if (pickerOpen) {
        TrustedContactSheet(
            contacts = recipients,
            selectedHex = recipient?.nodeIdHex,
            onSelect = {
                onSelectRecipient(it)
                // The usual error here is "choose a contact", which this answers.
                if (sendError != null) onDismissError()
                pickerOpen = false
            },
            onDismiss = { pickerOpen = false }
        )
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            containerColor = Ink.surfaceRaised,
            title = { Text("Discard this message?", color = Ink.text) },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; onBack() }) { Text("Discard", color = Ink.sosLight) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing", color = Ink.text) }
            }
        )
    }
}

/** The text of a message. The line with the cursor is always seen, also when the keyboard opens over it or dictated words arrive. */
@Composable
internal fun MessageEditor(field: TextFieldValue, onChange: (TextFieldValue) -> Unit, hint: String, modifier: Modifier = Modifier, fieldModifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val margin = with(LocalDensity.current) { 10.dp.toPx() }
    LaunchedEffect(field.text, field.selection, layout, scroll.viewportSize) {
        // Between a change of the text and its new layout there is nothing to measure yet.
        val lines = layout?.takeIf { it.layoutInput.text.text == field.text } ?: return@LaunchedEffect
        if (scroll.viewportSize == 0) return@LaunchedEffect
        val cursor = lines.getCursorRect(field.selection.end)
        scroll.scrollTo(TextCursor.scrollFor(cursor.top, cursor.bottom, scroll.value, scroll.viewportSize, margin))
    }
    Box(modifier.fillMaxWidth().verticalScroll(scroll)) {
        BasicTextField(
            value = field,
            onValueChange = onChange,
            onTextLayout = { layout = it },
            textStyle = TextStyle(color = Ink.text, fontSize = 24.sp, lineHeight = 34.sp),
            cursorBrush = SolidColor(Ink.gold),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().then(fieldModifier),
            decorationBox = { inner ->
                if (field.text.isEmpty()) Text(hint, color = Ink.quiet, fontSize = 24.sp, lineHeight = 34.sp)
                inner()
            }
        )
    }
}

/** What the microphone is doing, and when the message goes out by itself. */
@Composable
private fun DictationLine(sendsIn: Int?, to: String?, onDictate: () -> Unit, onKeep: () -> Unit, modifier: Modifier = Modifier) {
    val listening = DictationSession.listening
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(50)).background(if (listening) Ink.gold else Ink.surfaceRaised).clickable(onClick = onDictate),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Mic, contentDescription = if (listening) "Stop listening" else "Dictate", tint = if (listening) Ink.onGold else Ink.gold, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(14.dp))
        Text(
            when {
                sendsIn != null -> "Sending to ${to.orEmpty()} in $sendsIn"
                DictationSession.speaking -> "Listening…"
                DictationSession.working > 0 -> "Writing down what you said…"
                listening -> "Listening. Touch the text to change it."
                else -> "Dictate"
            },
            color = if (sendsIn != null || listening) Ink.gold else Ink.muted, fontSize = 15.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }
        )
        if (sendsIn != null) TextButton(onClick = onKeep) { Text("WAIT", color = Ink.text, fontWeight = FontWeight.SemiBold) }
    }
}

@Composable
private fun rememberLastNonNull(value: String?): String? {
    var last by remember { mutableStateOf(value) }
    if (value != null && value != last) last = value
    return value ?: last
}

@Composable
private fun RecipientLine(name: String?, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .padding(top = 14.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Ink.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("To", color = Ink.muted, fontSize = 16.sp)
        Text("  ·  ", color = Ink.quiet, fontSize = 16.sp)
        Text(
            name ?: "Select trusted contact",
            color = if (name == null) Ink.body else Ink.text,
            fontSize = 17.sp,
            fontWeight = if (name == null) FontWeight.Normal else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Change recipient", tint = Ink.muted)
    }
}

/**
 * Warm-red inline notice with one action. Both states this screen has to be honest about use it,
 * so neither is a system dialog that interrupts typing.
 */
@Composable
private fun NoticeStrip(text: String, action: String, onAction: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .clip(RoundedCornerShape(18.dp))
            .background(Ink.sosSurface)
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 5.dp).size(9.dp).clip(RoundedCornerShape(50)).background(Ink.sos))
            Spacer(Modifier.width(11.dp))
            Text(text, color = Ink.body, fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 20.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            action,
            color = Ink.gold,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            modifier = Modifier
                .align(Alignment.End)
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onAction)
                .padding(horizontal = 14.dp, vertical = 7.dp)
        )
    }
}

/**
 * The contacts, by name, each with whether they were met in person.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrustedContactSheet(
    contacts: List<RecipientOption>,
    selectedHex: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Ink.surface,
        scrimColor = Color.Black.copy(alpha = 0.55f),
        dragHandle = { SheetHandle() },
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Text(
                "Who is it for?",
                color = Ink.text,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp)
            )
            if (contacts.isEmpty()) {
                Text(
                    "No contacts yet. Add someone from the You page.",
                    color = Ink.muted,
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                )
            }
            contacts.forEach { contact ->
                val isSelected = contact.nodeIdHex == selectedHex
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { scope.launch { sheetState.hide(); onSelect(contact.nodeIdHex) } }
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            contact.name,
                            color = Ink.text,
                            fontSize = 18.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            verifiedWord(contact.verified),
                            color = Ink.quiet,
                            fontSize = 13.sp,
                            letterSpacing = 0.4.sp,
                            maxLines = 1
                        )
                    }
                    if (isSelected) Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = Ink.gold, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}
