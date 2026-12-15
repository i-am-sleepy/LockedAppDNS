package com.shishir.appdns.ui.screens

import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.shishir.appdns.lock.PairingViewModel
import com.shishir.appdns.lock.PairingViewModel.UiState

@Composable
fun PairingScreen(onDone: () -> Unit, vm: PairingViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Accountability partner", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        val muted = MaterialTheme.colorScheme.onSurfaceVariant

        when (val s = state) {
            UiState.Idle -> {
                Text(
                    "Pick someone you trust. They install AppDNS Approver on their own phone and scan the code you create here. " +
                        "You only do this once. When pairing finishes, the lock turns on.",
                    fontSize = 13.sp, color = muted, textAlign = TextAlign.Center
                )
                Button(onClick = { vm.begin() }, Modifier.fillMaxWidth()) { Text("Create pairing code") }
            }
            UiState.Working -> {
                Spacer(Modifier.height(24.dp))
                CircularProgressIndicator()
                Text("Contacting the server…", fontSize = 13.sp, color = muted)
            }
            is UiState.Waiting -> {
                Text(
                    "Ask your partner to open AppDNS Approver and scan this code. Keep this screen open.",
                    fontSize = 13.sp, color = muted, textAlign = TextAlign.Center
                )
                val bmp = remember(s.code) { qrBitmap(s.code).asImageBitmap() }
                Image(bmp, contentDescription = "Pairing QR code", modifier = Modifier.size(280.dp), filterQuality = FilterQuality.None)
                OutlinedButton(
                    onClick = { clipboard.setText(AnnotatedString(s.code)) },
                    Modifier.fillMaxWidth()
                ) { Text("Copy pairing code instead") }
                Text("Waiting for your partner…", fontSize = 12.sp, color = muted)
            }
            is UiState.Paired -> {
                Text("Paired", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("Partner key ${s.partnerFp}", fontSize = 13.sp, color = muted)
                Text(
                    "The lock is now on. From here, changes need your partner's approval.",
                    fontSize = 13.sp, color = muted, textAlign = TextAlign.Center
                )
                Button(onClick = onDone, Modifier.fillMaxWidth()) { Text("Done") }
            }
            is UiState.Failed -> {
                Text(s.message, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                Button(onClick = { vm.begin() }, Modifier.fillMaxWidth()) { Text("Try again") }
            }
        }
    }
}

private fun qrBitmap(text: String, px: Int = 720): Bitmap {
    val hints = mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, px, px, hints)
    val pixels = IntArray(px * px)
    for (y in 0 until px) for (x in 0 until px) pixels[y * px + x] = if (m[x, y]) AColor.BLACK else AColor.WHITE
    return Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also { it.setPixels(pixels, 0, px, 0, 0, px, px) }
}
