package com.shishir.appdns.approver

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                Surface(Modifier.fillMaxSize()) { ApproverScreen() }
            }
        }
    }
}

@Composable
private fun ApproverScreen(vm: ApproverViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var pasted by remember { mutableStateOf("") }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("AppDNS Approver", fontSize = 24.sp, fontWeight = FontWeight.Bold)

        when (val s = state) {
            is ApproverViewModel.UiState.Working -> {
                CircularProgressIndicator()
                Text(s.step, color = muted)
            }
            is ApproverViewModel.UiState.Paired -> {
                val pending by vm.pending.collectAsStateWithLifecycle()
                val message by vm.message.collectAsStateWithLifecycle()
                val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
                LaunchedEffect(Unit) {
                    if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refresh() }

                Text("Paired", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text("You are the accountability partner for the locked phone (key ${s.lockFp}).", color = muted)
                Text(
                    "Unlock requests arrive as notifications. You can approve, enter your own number of minutes, or reject " +
                        "without opening this app. Allow notifications, and exempt this app from battery optimisation, so they arrive reliably.",
                    color = muted, fontSize = 13.sp
                )
                message?.let {
                    Text(it, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }

                Text("Open requests", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (pending.isEmpty()) {
                    Text("None right now.", color = muted)
                }
                pending.forEach { req ->
                    var minutes by remember(req.id) { mutableStateOf("30") }
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (req.reason.isBlank()) "Unlock request" else "Unlock request: ${req.reason}", fontWeight = FontWeight.Medium)
                        OutlinedTextField(
                            minutes, { minutes = it.filter(Char::isDigit).take(3) },
                            Modifier.fillMaxWidth(), singleLine = true, label = { Text("Minutes (1–720)") }
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { vm.decide(req.id, minutes.toLongOrNull() ?: 0L) },
                                enabled = (minutes.toLongOrNull() ?: 0L) in 1L..720L
                            ) { Text("Approve") }
                            OutlinedButton(onClick = { vm.decide(req.id, 0L) }) { Text("Reject") }
                        }
                    }
                }
                OutlinedButton(onClick = { vm.refresh() }, Modifier.fillMaxWidth()) { Text("Refresh") }
                Text("Your key ${s.ownFp}", color = muted, fontSize = 12.sp)
            }
            else -> {
                if (s is ApproverViewModel.UiState.Failed) {
                    Text(s.message, color = MaterialTheme.colorScheme.error)
                }
                Text(
                    "Someone asked you to be their accountability partner. On their phone choose Settings → Set up " +
                        "accountability partner, then scan the code they show you.",
                    color = muted
                )
                Button(
                    onClick = { scan(context, onText = { vm.pair(it) }, onError = { vm.fail(it) }) },
                    Modifier.fillMaxWidth()
                ) { Text("Scan QR code") }

                Text("No camera? Paste the pairing code instead:", color = muted, fontSize = 13.sp)
                OutlinedTextField(pasted, { pasted = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Pairing code") })
                OutlinedButton(
                    onClick = { vm.pair(pasted) },
                    Modifier.fillMaxWidth(),
                    enabled = pasted.isNotBlank()
                ) { Text("Pair with this code") }
            }
        }
    }
}

private fun scan(context: Context, onText: (String) -> Unit, onError: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { b -> b.rawValue?.let(onText) }
        .addOnFailureListener { onError(it.message ?: "The scanner is not available on this phone.") }
}
