package com.chmod777.itantra.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.identity.TrustedContact
import com.chmod777.itantra.rules.LinkPhy
import com.chmod777.itantra.rules.LongRangeSupport
import com.chmod777.itantra.service.ConnectedPhone
import com.chmod777.itantra.service.Experiments
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.transport.ble.longRangeSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Things that are being tried out. Each has a switch of its own. */
@Composable
internal fun ExperimentalScreen(contacts: List<TrustedContact>, onBack: () -> Unit, modifier: Modifier = Modifier, onAdvanced: () -> Unit = {}) = Column(
    modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding()
) {
    TopBar(title = "Experimental", onBack = onBack)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Text(
            "Being tried out. For a fair comparison, set both phones the same way.",
            color = Ink.muted, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 14.dp)
        )
        LongRangeSwitch()
        Spacer(Modifier.height(8.dp))
        HighPowerSwitch()
        Spacer(Modifier.height(8.dp))
        NameHintsSwitch()
        Spacer(Modifier.height(22.dp))
        ConnectedPhones(contacts)
        Spacer(Modifier.height(14.dp))
        LinkRow("Advanced", "How speech uses memory and battery.", onAdvanced)
        Spacer(Modifier.height(24.dp))
    }
}

/** How speech uses the phone. */
@Composable
internal fun AdvancedScreen(onBack: () -> Unit, modifier: Modifier = Modifier) = Column(
    modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding()
) {
    TopBar(title = "Advanced", onBack = onBack)
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        val atStart by Experiments.loadAtStart.on.collectAsState()
        val fast by Experiments.highPerformance.on.collectAsState()
        val oneKept by CaptureSession.speech.oneKept.collectAsState()
        SwitchRow("Load speech at start", "Speech is ready faster. Turn it off on phones with little memory.", atStart, onChange = Experiments.loadAtStart::set)
        Spacer(Modifier.height(8.dp))
        SwitchRow(
            "High performance",
            if (atStart) "Faster speech. Needs more memory and battery." else "Needs “Load speech at start”.",
            checked = fast && atStart, enabled = atStart, onChange = Experiments.highPerformance::set,
        )
        if (fast && atStart && oneKept) {
            Text("Not enough free memory for both languages. One is kept ready.", color = Ink.muted, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun NameHintsSwitch() {
    val on by Experiments.nameHints.on.collectAsState()
    SwitchRow("Name hints", "English speech listens for your contacts' names and Indian cities. The names stay on this phone.", on, onChange = Experiments.nameHints::set)
}

@Composable
private fun HighPowerSwitch() {
    val on by Experiments.highPower.on.collectAsState()
    SwitchRow("High power", "Others may find this phone from further away. Uses more battery. It does not make an open connection stronger.", on, onChange = Experiments.highPower::set)
}

@Composable
private fun LongRangeSwitch() {
    val context = LocalContext.current
    val radio by NetworkingRuntime.radioStatus.collectAsState()
    val support = remember(radio) { longRangeSupport(context) }
    val on by Experiments.longRange.on.collectAsState()
    SwitchRow(
        "Long range",
        when (support) {
            LongRangeSupport.YES -> "Slower, but may reach further. Works only when the other phone has it on too. Otherwise everything stays normal."
            LongRangeSupport.NO -> "This phone cannot do it."
            LongRangeSupport.NOT_KNOWN -> "Switch Bluetooth on to see whether this phone can do it."
        },
        checked = on && support != LongRangeSupport.NO,
        enabled = support == LongRangeSupport.YES || on && support == LongRangeSupport.NOT_KNOWN,
        onChange = Experiments.longRange::set,
    )
}

@Composable
private fun ConnectedPhones(contacts: List<TrustedContact>) {
    val phones by produceState(emptyList<ConnectedPhone>()) {
        while (true) {
            value = withContext(Dispatchers.IO) { NetworkingRuntime.session.value?.connectedPhones().orEmpty() }
            delay(1_000)
        }
    }
    SectionLabel("Connected phones")
    if (phones.isEmpty()) Text("None right now.", color = Ink.muted, fontSize = 14.sp)
    phones.forEach { phone ->
        Column(Modifier.padding(bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Ink.surface).padding(horizontal = 16.dp, vertical = 14.dp)) {
            val name = contacts.firstOrNull { it.nodeId.toHex() == phone.nodeIdHex }?.localName
            Text(name ?: "A phone nearby", color = Ink.text, fontSize = 16.sp)
            Spacer(Modifier.height(2.dp))
            Text(if (phone.facts.phy == LinkPhy.LONG) "Long range" else "Normal", color = Ink.gold, fontSize = 14.sp)
            Text(signalLine(phone), color = Ink.muted, fontSize = 13.sp)
            Text(
                phone.facts.messages?.let { "Messages: ${it.sent} sent, ${it.arrived} arrived, ${it.waiting} waiting" } ?: "Send it a message to see whose phone this is.",
                color = Ink.muted, fontSize = 13.sp,
            )
        }
    }
    Text("Messages are counted since you last changed a switch here.", color = Ink.quiet, fontSize = 13.sp)
}

/** Nearer to 0 is stronger. */
private fun signalLine(phone: ConnectedPhone): String {
    val dbm = phone.facts.signalDbm ?: return "Signal: not heard yet"
    val ago = (phone.heardAgoMs ?: 0) / 1_000
    return "Signal: $dbm dBm" + if (ago >= 5) ", heard $ago seconds ago" else ""
}
