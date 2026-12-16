package com.shishir.appdns.approver

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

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
    var scanning by remember { mutableStateOf(false) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true
        else vm.fail("Camera permission was denied. Allow the camera for AppDNS Approver, or paste the pairing code instead.")
    }

    if (scanning) {
        QrScanner(
            onResult = { scanning = false; vm.pair(it) },
            onCancel = { scanning = false }
        )
        return
    }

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
                val lastSeen by vm.lastSeen.collectAsStateWithLifecycle()
                Text(
                    lastSeen?.let { "Their phone last checked in ${ago(it)}." } ?: "Their phone has not checked in yet.",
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
                        if (req.isRelease) {
                            Text("Request to REMOVE the lock completely", fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.error)
                            Text("Approving ends your role as their partner. They can then pair with someone else.", color = muted, fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = { vm.release() }) { Text("Approve removal") }
                                OutlinedButton(onClick = { vm.decide(req.id, 0L) }) { Text("Reject") }
                            }
                        } else {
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
                }
                OutlinedButton(onClick = { vm.refresh() }, Modifier.fillMaxWidth()) { Text("Refresh") }

                val issued by vm.code.collectAsStateWithLifecycle()
                val clipboard = LocalClipboardManager.current
                var codeMinutes by remember { mutableStateOf("15") }
                Text("Emergency code", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "A one-time code you read out to them when you cannot answer a request. It works once and is valid for 10 minutes.",
                    color = muted, fontSize = 13.sp
                )
                OutlinedTextField(
                    codeMinutes, { codeMinutes = it.filter(Char::isDigit).take(3) },
                    Modifier.fillMaxWidth(), singleLine = true, label = { Text("Unlock length in minutes (1–120)") }
                )
                Button(
                    onClick = { vm.makeCode(codeMinutes.toLongOrNull() ?: 0L) },
                    Modifier.fillMaxWidth(),
                    enabled = (codeMinutes.toLongOrNull() ?: 0L) in 1L..120L
                ) { Text("Generate unlock code") }
                issued?.let {
                    Text(it.code, fontSize = 26.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                    Text(
                        if (it.release) "Valid for 10 minutes · works once · REMOVES the lock completely"
                        else "Valid for 10 minutes · works once · unlocks for ${it.minutes} min",
                        color = muted, fontSize = 13.sp
                    )
                    OutlinedButton(onClick = { clipboard.setText(AnnotatedString(it.code)) }, Modifier.fillMaxWidth()) { Text("Copy code") }
                }

                var confirmRemoval by remember { mutableStateOf(false) }
                var confirmRelease by remember { mutableStateOf(false) }
                Text("Remove the lock", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                OutlinedButton(onClick = { confirmRemoval = true }, Modifier.fillMaxWidth()) { Text("Generate removal code") }
                OutlinedButton(onClick = { confirmRelease = true }, Modifier.fillMaxWidth()) { Text("Release") }
                if (confirmRemoval) {
                    AlertDialog(
                        onDismissRequest = { confirmRemoval = false },
                        title = { Text("Generate a removal code?") },
                        text = { Text("Whoever enters this code on their phone removes the lock completely. Give it only to them, and only if you mean it.") },
                        confirmButton = { TextButton(onClick = { confirmRemoval = false; vm.makeCode(0L, release = true) }) { Text("Generate") } },
                        dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Cancel") } }
                    )
                }
                if (confirmRelease) {
                    AlertDialog(
                        onDismissRequest = { confirmRelease = false },
                        title = { Text("Release this person?") },
                        text = { Text("This removes the lock from their phone right away and ends your role as their partner.") },
                        confirmButton = { TextButton(onClick = { confirmRelease = false; vm.release() }) { Text("Release") } },
                        dismissButton = { TextButton(onClick = { confirmRelease = false }) { Text("Cancel") } }
                    )
                }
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
                    onClick = {
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            scanning = true
                        } else {
                            cameraLauncher.launch(Manifest.permission.CAMERA)
                        }
                    },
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

private fun ago(ms: Long): String {
    val m = (System.currentTimeMillis() - ms) / 60_000L
    return when {
        m < 1L -> "just now"
        m < 60L -> "$m min ago"
        m < 48L * 60L -> "${m / 60L} h ago"
        else -> "${m / (24L * 60L)} days ago"
    }
}
