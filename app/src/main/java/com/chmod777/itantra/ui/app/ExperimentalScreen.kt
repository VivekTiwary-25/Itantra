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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
        Spacer(Modifier.height(24.dp))
    }
}
