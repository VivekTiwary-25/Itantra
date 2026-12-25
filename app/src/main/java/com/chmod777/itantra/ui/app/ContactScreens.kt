package com.chmod777.itantra.ui.app

import android.Manifest
import android.content.pm.PackageManager
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.chmod777.itantra.people.ScanState
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Scan someone's code. The payload goes straight up to [onCode], which verifies it; nothing
 * here decides whether a code is trustworthy.
 */
@Composable
internal fun QrScanScreen(
    onBack: () -> Unit,
    scan: ScanState,
    onCode: (String) -> Unit,
    onAgain: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val view = LocalView.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var asked by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        asked = true
    }
    LaunchedEffect(Unit) { if (!granted) permission.launch(Manifest.permission.CAMERA) }

    val onDecoded: (String) -> Unit = { payload ->
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        onCode(payload)
    }

    Box(modifier.fillMaxSize().background(Ink.deep)) {
        // The camera reads one code. After that this screen says what becomes of it.
        if (granted && scan == ScanState.Idle) {
            CameraPreview(onDecoded = onDecoded)
            // Keeps the header and caption legible over a bright camera scene.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Ink.deep.copy(alpha = 0.92f),
                            0.22f to Ink.deep.copy(alpha = 0.35f),
                            0.62f to Ink.deep.copy(alpha = 0.35f),
                            0.78f to Ink.deep.copy(alpha = 0.9f),
                        )
                    )
            )
        }

        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            TopBar(title = "Scan their code", onBack = onBack)
            Spacer(Modifier.weight(1f))
            Viewfinder(Modifier.size(250.dp))
            Spacer(Modifier.height(28.dp))
            val (title, about) = when (scan) {
                is ScanState.Trying ->
                    if (scan.slow) "Still adding ${scan.name}…" to "Bluetooth is slow just now. Stay close to each other, it keeps trying."
                    else "Adding ${scan.name}…" to "Both of you will see it when it is done."
                is ScanState.Failed -> when (scan.why) {
                    ScanState.Why.NOT_A_CODE -> "That is not an iTantra code" to "Ask them to open Add someone, and scan the code there."
                    ScanState.Why.OWN_CODE -> "That is your own code" to "Scan the code on the other phone."
                    ScanState.Why.OLD_OR_USED -> "That code was used or is too old" to "Their screen shows a fresh one. Scan that."
                    ScanState.Why.NOT_REACHED -> "Their phone was not reached" to "Nobody was added. Check that Bluetooth is on for both phones, and try again."
                }
                ScanState.Idle ->
                    if (granted || !asked) "Scan their iTantra code" to "They find it under Add someone"
                    else "Camera access is needed to scan" to "Or let them scan your code instead"
            }
            Text(title, color = Ink.text, fontSize = 18.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
            Spacer(Modifier.height(6.dp))
            Text(about, color = Ink.muted, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 32.dp))
            if (!granted && asked) {
                TextButton(onClick = { permission.launch(Manifest.permission.CAMERA) }) {
                    Text("Allow camera", color = Ink.gold, fontSize = 16.sp)
                }
            }
            if (scan is ScanState.Failed) {
                TextButton(onClick = onAgain) { Text("Scan again", color = Ink.gold, fontSize = 16.sp) }
            }
            Spacer(Modifier.weight(1.3f))
        }
    }
}

@Composable
private fun CameraPreview(onDecoded: (String) -> Unit) {
    val context = LocalContext.current
    val decoded by rememberUpdatedState(onDecoded)
    val barcodeView = remember {
        BarcodeView(context).apply {
            decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
            decodeSingle { result -> result.text?.takeIf { it.isNotEmpty() }?.let(decoded) }
        }
    }
    val lifecycle = (context as? ComponentActivity)?.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> barcodeView.resume()
                Lifecycle.Event.ON_PAUSE -> barcodeView.pause()
                else -> Unit
            }
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            barcodeView.pause()
        }
    }
    AndroidView(factory = { barcodeView }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun Viewfinder(modifier: Modifier) {
    Canvas(modifier) {
        val len = size.minDimension * 0.18f
        val w = 4.dp.toPx()
        val c = Ink.gold
        val max = size.width
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(c, Offset(x, y), Offset(x + dx * len, y), w, StrokeCap.Round)
            drawLine(c, Offset(x, y), Offset(x, y + dy * len), w, StrokeCap.Round)
        }
        corner(0f, 0f, 1f, 1f)
        corner(max, 0f, -1f, 1f)
        corner(0f, max, 1f, -1f)
        corner(max, max, -1f, -1f)
    }
}

/** Warm-red inline note, same shape as the capture errors but without an action. */
@Composable
internal fun WarningStrip(text: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Ink.sosSurface)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(text, color = Ink.body, fontSize = 15.sp, lineHeight = 21.sp)
    }
}
