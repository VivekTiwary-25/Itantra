package com.chmod777.itantra.service

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.chmod777.itantra.MainActivity
import com.chmod777.itantra.crypto.toHex
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.ui.app.Ink
import com.chmod777.itantra.ui.app.ItantraTheme
import com.chmod777.itantra.ui.app.PrimaryPill
import kotlinx.coroutines.delay

/** The full-screen card of a priority person's ring. It also shows over a locked screen, so it says who, and not what. */
class PriorityActivity : ComponentActivity() {
    private var person by mutableStateOf("")
    private var name by mutableStateOf("")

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
        read(intent)
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            ItantraTheme {
                // Seen somewhere else, or rung out: there is nothing left to answer here.
                LaunchedEffect(person) {
                    while (AlertCenter.isRingingFor(person)) delay(500)
                    finish()
                }
                val test = person == AlertCenter.TEST_PERSON
                val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
                val words = if (test || locked) null else NetworkingRuntime.dtn.deliveredMessages()
                    .filter { it.senderNodeId.toHex() == person }.maxByOrNull { it.receivedWallMs }?.text
                Column(
                    Modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.weight(1f))
                    Text(if (test) "Test ring" else name, color = Ink.gold, fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (test) "This is how a priority person's message rings." else words ?: "wrote to you",
                        color = Ink.text, fontSize = 22.sp, lineHeight = 31.sp, textAlign = TextAlign.Center, maxLines = 8, overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.weight(1f))
                    if (!test) {
                        PrimaryPill("Open", onClick = {
                            seen()
                            startActivity(
                                Intent(this@PriorityActivity, MainActivity::class.java).putExtra(AlertCenter.EXTRA_OPEN, AlertCenter.OPEN_PERSON + person)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            )
                        })
                        Spacer(Modifier.height(12.dp))
                    }
                    PrimaryPill(if (test) "Stop" else "I have seen it", onClick = ::seen, color = Ink.surfaceRaised, contentColor = Ink.text)
                }
            }
        }
    }

    private fun seen() {
        AlertCenter.onAction(AlertCenter.ACTION_PRIORITY_SEEN, person)
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent) {
        person = intent.data?.schemeSpecificPart.orEmpty()
        name = intent.getStringExtra(NAME).orEmpty()
    }

    companion object { const val NAME = "name" }
}
