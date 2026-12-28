package com.chmod777.itantra.service

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.MainActivity
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.ui.app.Ink
import com.chmod777.itantra.ui.app.ItantraTheme
import com.chmod777.itantra.ui.app.PrimaryPill
import kotlinx.coroutines.delay

/** A first responder's alarm on a phone that is locked or dark. It shows over a locked screen, so it says that someone needs help, and not what they wrote. */
class SosAlertActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ItantraNetwork.init(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        setContent {
            ItantraTheme {
                // Seen somewhere else, over, or rung out: there is nothing left to answer here.
                LaunchedEffect(Unit) {
                    while (AlertCenter.sosAlarmRunning) delay(500)
                    finish()
                }
                val offers by NetworkingRuntime.sos.incomingOffers.collectAsState()
                val bright by SosFlash.screen.collectAsState()
                SosAlertPage(offers.count { it.needsSomeone && it.isOpen }, bright, onOpen = ::open, onSeen = ::seen, onMute = { AlertCenter.muteSos(); finish() })
            }
        }
    }

    private fun open() {
        seen()
        startActivity(
            Intent(this, MainActivity::class.java).putExtra(AlertCenter.EXTRA_OPEN, AlertCenter.OPEN_SOS_LIST)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
    }

    private fun seen() {
        AlertCenter.onSosSeen()
        finish()
    }
}

/** The words stand on a panel that stays dark, so that they can be read while the rest flashes. Never red: that is the worst colour for people whom flashing makes ill. */
@androidx.compose.runtime.Composable
internal fun SosAlertPage(people: Int, bright: Boolean, onOpen: () -> Unit, onSeen: () -> Unit, onMute: () -> Unit) = Box(
    Modifier.fillMaxSize().background(if (bright) Color(0xFFFFF1D6) else Ink.night).statusBarsPadding().navigationBarsPadding().padding(24.dp),
    contentAlignment = Alignment.Center
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Ink.night).padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("SOS", color = Ink.sos, fontSize = 52.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text(
            if (people > 1) "$people people nearby need help" else "Someone nearby needs help",
            color = Ink.text, fontSize = 24.sp, lineHeight = 32.sp, textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(32.dp))
        PrimaryPill("See who needs help", onClick = onOpen)
        Spacer(Modifier.height(12.dp))
        PrimaryPill("I have seen it", onClick = onSeen, color = Ink.surfaceRaised, contentColor = Ink.text)
        Spacer(Modifier.height(12.dp))
        PrimaryPill("Mute all SOS for 1 hour", onClick = onMute, color = Ink.surfaceRaised, contentColor = Ink.text)
    }
}
