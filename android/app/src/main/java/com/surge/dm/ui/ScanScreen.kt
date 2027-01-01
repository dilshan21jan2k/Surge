@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.surge.dm.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Invitation
import com.surge.dm.engine.link.Link
import com.surge.dm.engine.link.LinkException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

private val Night = Color(0xFF101113)

private fun hasCamera(ctx: Context) = ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
private fun mayLook(ctx: Context) = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** What a failed attempt says. */
private fun reason(e: Exception) = (e as? LinkException)?.message ?: "That didn't work. Try again."

/** Looks for the code of another device with the camera, and links the two. [onLinked] comes once they know each other. */
@Composable
fun ScanScreen(onBack: () -> Unit, onLinked: (Device) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var allowed by remember { mutableStateOf(mayLook(ctx)) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it; asked = true }
    // It may have been allowed in Android's settings meanwhile.
    LifecycleResumeEffect(Unit) { allowed = mayLook(ctx); onPauseOrDispose { } }
    LaunchedEffect(Unit) { if (!allowed && !asked && hasCamera(ctx)) ask.launch(Manifest.permission.CAMERA) }
    var typing by rememberSaveable { mutableStateOf(!hasCamera(ctx)) }
    var joining by remember { mutableStateOf<String?>(null) }
    var wrong by remember { mutableStateOf<String?>(null) }
    LightBars()

    fun found(text: String) {
        if (joining != null || typing) return
        val i = Invitation.read(text)
        if (i == null) { wrong = "This isn't Surge's code. Point the camera at the code in Surge on the other device."; return }
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        joining = i.name; wrong = null
        scope.launch {
            try { onLinked(Link.join(i)) } catch (e: CancellationException) { throw e } catch (e: Exception) { wrong = reason(e); delay(2_500); joining = null }
        }
    }

    Box(Modifier.fillMaxSize().background(Night)) {
        if (allowed) CameraView(::found, onBroken = { wrong = "The camera can't be used right now. You can type the code instead." })
        Finder()
        Box(Modifier.fillMaxWidth().height(270.dp).background(Brush.verticalGradient(listOf(Night, Night.copy(alpha = 0.85f), Color.Transparent))))
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(290.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Night.copy(alpha = 0.85f), Night))))
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(4.dp)) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
            Text("Scan the code of\nthe other device", Modifier.padding(start = 16.dp, top = 8.dp), Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
        if (joining != null && wrong == null) LoadingIndicator(Modifier.align(Alignment.Center).size(96.dp), color = Color.White)
        if (!allowed && hasCamera(ctx)) Button(
            onClick = {
                // After a second "no" Android doesn't ask any more: then only its settings help.
                val again = (ctx as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true
                if (!asked || again) ask.launch(Manifest.permission.CAMERA)
                else ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
            },
            modifier = Modifier.align(Alignment.Center).height(52.dp),
        ) { Icon(Icons.Rounded.PhotoCamera, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)); Text("Allow camera") }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                wrong ?: joining?.let { "Connecting with $it…" } ?: if (allowed) "On the other device, open Surge, then Connected devices, and choose \"Show code\"." else "The camera is only used to read the code. No picture is kept.",
                color = Color.White.copy(alpha = if (wrong != null) 1f else 0.85f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (wrong != null) FontWeight.Medium else FontWeight.Normal,
            )
            Spacer(Modifier.height(20.dp))
            FilledTonalButton({ typing = true }, Modifier.fillMaxWidth().height(52.dp)) {
                Icon(Icons.Rounded.Dialpad, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)); Text("Type the code instead")
            }
        }
    }
    if (typing) CodeDialog(onDismiss = { typing = false; if (!hasCamera(ctx)) onBack() }, onLinked = onLinked)
}

/** The six digits that the other device shows with its code. */
@Composable
fun CodeDialog(onDismiss: () -> Unit, onLinked: (Device) -> Unit) {
    val scope = rememberCoroutineScope()
    var code by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    fun go() {
        if (busy || code.length != 6) return
        busy = true; wrong = null
        scope.launch {
            try { onLinked(Link.join(code)) } catch (e: CancellationException) { throw e } catch (e: Exception) { wrong = reason(e); busy = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { if (busy) LoadingIndicator(Modifier.size(28.dp)) else Icon(Icons.Rounded.Dialpad, null) },
        title = { Text(if (busy) "Connecting…" else "Type the code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Surge on the other device shows six digits: Connected devices › Show code.")
                BasicTextField(
                    code, { code = it.filter(Char::isDigit).take(6); wrong = null }, Modifier.fillMaxWidth().focusRequester(focus), enabled = !busy, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { go() },
                    decorationBox = { Digits(code, bad = wrong != null) },
                )
                wrong?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(::go, enabled = code.length == 6 && !busy) { Text("Connect") } },
        dismissButton = { TextButton(onDismiss, enabled = !busy) { Text("Cancel") } },
    )
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** A box for each digit, in two groups of three, as they are shown. */
@Composable
private fun Digits(code: String, bad: Boolean) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    val s = MaterialTheme.colorScheme
    repeat(6) { i ->
        if (i == 3) Spacer(Modifier.width(4.dp))
        val shape = RoundedCornerShape(14.dp)
        Box(
            Modifier.weight(1f).height(56.dp).background(s.surfaceContainerHighest, shape)
                .border(2.dp, if (bad) s.error else if (i == code.length) s.primary else Color.Transparent, shape),
            Alignment.Center,
        ) { Text(code.getOrNull(i)?.toString().orEmpty(), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = s.onSurface) }
    }
}

/** Darkens everything around the place where the code belongs. */
@Composable
private fun Finder() = Canvas(Modifier.fillMaxSize()) {
    val w = minOf(288.dp.toPx(), size.width * 0.74f)
    val box = Rect(Offset(size.width / 2 - w / 2, size.height / 2 - w / 2), Size(w, w))
    val hole = Path().apply { addRoundRect(RoundRect(box, CornerRadius(32.dp.toPx()))) }
    drawPath(Path().apply { op(Path().apply { addRect(Rect(Offset.Zero, size)) }, hole, PathOperation.Difference) }, Color.Black.copy(alpha = 0.6f))
    drawPath(hole, Color.White, style = Stroke(4.dp.toPx()))
}

/** White signs in the status bar, as long as this is on the screen. */
@Composable
private fun LightBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        val (status, navigation) = (bars?.isAppearanceLightStatusBars == true) to (bars?.isAppearanceLightNavigationBars == true)
        bars?.isAppearanceLightStatusBars = false; bars?.isAppearanceLightNavigationBars = false
        onDispose { bars?.isAppearanceLightStatusBars = status; bars?.isAppearanceLightNavigationBars = navigation }
    }
}

@Composable
private fun CameraView(onText: (String) -> Unit, onBroken: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val found by rememberUpdatedState(onText)
    val broken by rememberUpdatedState(onBroken)
    val view = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER; implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    DisposableEffect(owner) {
        val reading = Executors.newSingleThreadExecutor()
        val main = ContextCompat.getMainExecutor(ctx)
        val coming = ProcessCameraProvider.getInstance(ctx)
        var gone = false
        var camera: ProcessCameraProvider? = null
        coming.addListener({
            if (!gone) try {
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                // Enough to read the code from across the desk.
                val size = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(android.util.Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                val look = ImageAnalysis.Builder().setResolutionSelector(size).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                look.setAnalyzer(reading) { image -> image.use { codeIn(it) }?.let { text -> main.execute { if (!gone) found(text) } } }
                camera = coming.get().apply {
                    unbindAll()
                    val which = if (hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                    bindToLifecycle(owner, which, preview, look)
                }
            } catch (e: Exception) { broken() }
        }, main)
        onDispose { gone = true; runCatching { camera?.unbindAll() }; reading.shutdown() }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

private fun codeIn(image: ImageProxy): String? {
    val plane = image.planes[0]
    val bytes = ByteArray(plane.buffer.remaining()).also { plane.buffer.get(it) }
    return codeIn(bytes, plane.rowStride, image.width, image.height)
}

/** The text of a QR code in a picture, of which only the brightness counts: one byte for each dot, [stride] in a row. */
internal fun codeIn(light: ByteArray, stride: Int, width: Int, height: Int): String? = runCatching {
    // The last row may end early.
    val all = if (light.size >= stride * height) light else light.copyOf(stride * height)
    val source = PlanarYUVLuminanceSource(all, stride, height, 0, 0, width, height, false)
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))).text
}.getOrNull()
