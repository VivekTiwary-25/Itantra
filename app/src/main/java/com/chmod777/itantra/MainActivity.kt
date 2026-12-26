package com.chmod777.itantra

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.chmod777.itantra.service.AlertCenter
import com.chmod777.itantra.service.MeshService
import com.chmod777.itantra.service.NetworkingRuntime
import com.chmod777.itantra.voice.DictationSession
import android.graphics.Color
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.chmod777.itantra.network.ItantraNetwork
import com.chmod777.itantra.ui.app.Ink
import com.chmod777.itantra.ui.app.ITantraApp
import com.chmod777.itantra.ui.app.ItantraTheme

/**
 * The shell. Everything the app does lives in [ITantraApp] and the state holder behind it
 * (ui/app/AppState.kt); this class only opens the engine and hands over to Compose.
 */
class MainActivity : ComponentActivity() {
    /** Where a tapped notification wants to go, until the screens have gone there. */
    private var opening by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) opening = intent.getStringExtra(AlertCenter.EXTRA_OPEN)
        // Opens the networking store and identity before any screen reads them.
        ItantraNetwork.init(this)
        // The app is always dark, so the clock and battery must be light, whatever the phone's own theme.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            // No Scaffold: every screen applies its own status-bar, navigation-bar and IME
            // padding, and the Scaffold was adding the same insets a second time. With the
            // keyboard open that left the composer no room for the message being written.
            ItantraTheme {
                Box(Modifier.fillMaxSize().background(Ink.night)) {
                    ITantraApp(opening = opening, onOpened = { opening = null })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        opening = intent.getStringExtra(AlertCenter.EXTRA_OPEN)
    }

    override fun onPause() {
        // From here on the user may not see the text any more, so it does not go out by itself.
        DictationSession.onAway()
        super.onPause()
    }

    override fun onStop() {
        // In another app dictation goes on, with its notification. With the screen off nobody is dictating.
        val dictating = MeshService.hearsInBackground && getSystemService(PowerManager::class.java).isInteractive
        if (!dictating && !isChangingConfigurations) DictationSession.stop()
        NetworkingRuntime.appOpen = false
        AlertCenter.showInvitation()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        DictationSession.onBack()
        NetworkingRuntime.appOpen = true
        AlertCenter.showInvitation()
        // A permission or a switch may have changed while the app was in the background.
        ItantraNetwork.refresh()
    }
}

@Preview(showBackground = true)
@Composable
fun ITantraAppPreview() {
    ItantraTheme {
        ITantraApp()
    }
}
