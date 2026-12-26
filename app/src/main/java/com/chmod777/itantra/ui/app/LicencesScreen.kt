package com.chmod777.itantra.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private class Licensed(val name: String, val use: String, val copyright: String, val licence: String)

/** Everything in the app that others made, with the notices their licences ask for. The texts are in assets/licences. */
@Composable
internal fun LicencesScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    val assets = LocalContext.current.assets
    fun read(name: String) = assets.open("licences/$name.txt").use { String(it.readBytes()) }
    val parts = remember {
        read("list").lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { line -> line.split('|').map { it.trim() }.let { Licensed(it[0], it[1], it[2], it[3]) } }
    }
    val texts = remember { parts.map { it.licence }.distinct().map { it to read(it) } }
    Column(modifier.fillMaxSize().background(Ink.night).statusBarsPadding().navigationBarsPadding()) {
        TopBar(title = "Licences", onBack = onBack)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
            items(parts) { part ->
                Text(part.name, color = Ink.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("${part.use}. ${title(part.licence)}", color = Ink.muted, fontSize = 13.sp, lineHeight = 18.sp)
                Text(part.copyright, color = Ink.quiet, fontSize = 13.sp, lineHeight = 18.sp)
                Spacer(Modifier.height(16.dp))
            }
            items(texts) { (licence, text) ->
                Spacer(Modifier.height(16.dp))
                Text(title(licence), color = Ink.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(text.trim(), color = Ink.muted, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}

private fun title(licence: String) = when (licence) {
    "mit" -> "MIT licence"
    "apache-2.0" -> "Apache licence 2.0"
    "cc-by-4.0" -> "Creative Commons Attribution 4.0"
    "unicode" -> "Unicode licence"
    "cmudict" -> "CMU dictionary licence"
    else -> licence
}
