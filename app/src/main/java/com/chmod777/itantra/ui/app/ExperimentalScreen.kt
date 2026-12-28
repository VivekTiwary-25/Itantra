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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.rules.LongRangeSupport
import com.chmod777.itantra.service.Experiments
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.transport.ble.longRangeSupport

/** Things that are being tried out. Each has a switch of its own. */
@Composable
internal fun ExperimentalScreen(onBack: () -> Unit, modifier: Modifier = Modifier) = Column(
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
