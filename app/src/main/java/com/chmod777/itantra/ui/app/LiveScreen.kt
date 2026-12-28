package com.chmod777.itantra.ui.app

import android.text.format.DateFormat
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.live.LiveEnd
import com.chmod777.itantra.live.LiveState

/**
 * Two people talking. What is said travels as text and is read aloud on the other phone. Leaving
 * this screen does not end it; the button does.
 */
@Composable
internal fun LiveScreen(
    state: LiveState,
    name: String,
    verified: Boolean,
    /** Why the last session ended. Shown once nothing is open any more. */
    ended: LiveEnd?,
    /** Everything said since it opened, newest first. */
    said: List<UiMessage>,
    /** Those that came too late to be spoken, and when they were said. */
    late: Map<String, Long>,
    holdToTalk: Boolean,
    onHoldToTalk: (Boolean) -> Unit,
    speaking: Boolean,
    problem: String?,
    onPress: (Boolean) -> Unit,
    onJoin: () -> Unit,
    onLeave: () -> Unit,
    onCallAgain: (() -> Unit)?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val open = state as? LiveState.Open
    Column(modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar(title = name, onBack = onBack, titleAccessory = { Text(verifiedWord(verified), color = if (verified) Ink.gold else Ink.quiet, fontSize = 13.sp) })
        Text(
            when (state) {
                is LiveState.Calling -> "Calling. It starts when they join."
                is LiveState.Invited -> "$name wants to talk live"
                is LiveState.Open -> if (state.reachable) "Live" else "Out of reach just now. What you say waits and goes out when they are back."
                LiveState.Idle -> endedLine(ended, name)
            },
            color = if (open?.reachable == true) Ink.gold else Ink.muted, fontSize = 15.sp, lineHeight = 21.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 28.dp)
        )
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(said, key = { it.id }) { message -> Said(message, late[message.id]) }
        }
        if (problem != null && open != null) WarningStrip(problem, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        when (state) {
            is LiveState.Open -> {
                val orb = if (speaking) OrbState.HELD else OrbState.IDLE
                TalkOrb(
                    state = orb,
                    diameter = 132.dp,
                    modifier = if (!holdToTalk) Modifier else Modifier.holdToTalk(
                        enabled = true,
                        onHoldStart = { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); onPress(true) },
                        onHoldEnd = { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onPress(false) }
                    )
                ) { Icon(Icons.Rounded.Mic, contentDescription = if (holdToTalk) "Hold to talk" else null, tint = Ink.onGold, modifier = Modifier.size(40.dp)) }
                Spacer(Modifier.height(18.dp))
                StatusLine(if (speaking) "Listening…" else if (holdToTalk) "Hold to talk" else "Just talk. Each pause sends what you said.", color = if (speaking) Ink.gold else Ink.muted)
                Spacer(Modifier.height(14.dp))
                Column(Modifier.padding(horizontal = 20.dp)) {
                    SwitchRow("Hold to talk", if (holdToTalk) "Like a walkie-talkie. Off works like a phone call." else "The microphone stays open, like in a phone call.", holdToTalk, onChange = onHoldToTalk)
                }
                PrimaryPill("Leave", onClick = onLeave, color = Ink.sos, contentColor = Ink.text, modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
            }
            is LiveState.Calling -> PrimaryPill("Stop calling", onClick = onLeave, color = Ink.surfaceRaised, contentColor = Ink.text, modifier = Modifier.padding(20.dp))
            is LiveState.Invited -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                PrimaryPill("Join", icon = Icons.Rounded.Call, onClick = onJoin)
                PrimaryPill("Not now", onClick = onLeave, color = Ink.surfaceRaised, contentColor = Ink.text)
            }
            LiveState.Idle -> Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (onCallAgain != null) PrimaryPill("Call again", icon = Icons.Rounded.Call, onClick = onCallAgain)
                PrimaryPill("Close", onClick = onBack, color = Ink.surfaceRaised, contentColor = Ink.text)
            }
        }
    }
}

private fun endedLine(why: LiveEnd?, name: String) = when (why) {
    LiveEnd.THEY_LEFT -> "$name left. The live session is over."
    LiveEnd.NOT_NOW -> "$name can't talk now."
    LiveEnd.NO_ANSWER -> "$name did not answer."
    LiveEnd.LOST -> "The phones lost each other. The live session is over."
    LiveEnd.YOU_LEFT, LiveEnd.MISSED, null -> "The live session is over."
}

@Composable
private fun Said(message: UiMessage, saidAtMs: Long?) {
    val mine = message.direction == Direction.OUTGOING
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        Text(
            message.body, color = if (mine) Ink.onGold else Ink.text, fontSize = 17.sp, lineHeight = 24.sp,
            modifier = Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(18.dp)).background(if (mine) Ink.gold else Ink.surface).padding(horizontal = 14.dp, vertical = 10.dp)
        )
        if (saidAtMs != null) {
            val at = DateFormat.getTimeFormat(LocalContext.current).format(saidAtMs)
            Text("Said at $at. It came late, so it was not spoken.", color = Ink.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, start = 6.dp))
        }
        message.delivery?.let { Text(it.tagText(), color = it.tagColor(), fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, start = 6.dp, end = 6.dp)) }
    }
}

/** Someone calls while the app is open, whatever is on the screen. */
@Composable
internal fun LiveInvitationCard(name: String, onJoin: () -> Unit, onNotNow: () -> Unit, modifier: Modifier = Modifier) = Column(
    modifier
        .fillMaxWidth()
        .statusBarsPadding()
        .padding(horizontal = 14.dp, vertical = 8.dp)
        .clayShadow(22.dp, elevation = 10.dp)
        .clip(RoundedCornerShape(22.dp))
        .background(Ink.surfaceRaised)
        .padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 6.dp)
) {
    Text("$name wants to talk live", color = Ink.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(2.dp))
    Text("Your microphone stays off until you join.", color = Ink.muted, fontSize = 14.sp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onNotNow) { Text("NOT NOW", color = Ink.text, fontWeight = FontWeight.SemiBold) }
        TextButton(onClick = onJoin) { Text("JOIN", color = Ink.gold, fontWeight = FontWeight.SemiBold) }
    }
}

/** Its own icon, so that nobody mistakes it for sending a message. */
@Composable
internal fun CallButton(onClick: () -> Unit) = Icon(
    Icons.Rounded.Call, contentDescription = "Talk live", tint = Ink.gold,
    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onClick).padding(11.dp).size(22.dp)
)

/** On Home, while a live session goes on behind it. */
@Composable
internal fun LiveStrip(line: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Ink.surfaceRaised).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    Icon(Icons.Rounded.Call, contentDescription = null, tint = Ink.gold, modifier = Modifier.size(18.dp))
    Text(line, color = Ink.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f).padding(start = 12.dp))
    Text("GO BACK", color = Ink.gold, fontSize = 14.sp, fontWeight = FontWeight.Bold)
}
