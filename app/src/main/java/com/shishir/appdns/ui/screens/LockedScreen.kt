package com.shishir.appdns.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shishir.appdns.lock.EmergencyCodes
import com.shishir.appdns.lock.LockManager
import com.shishir.appdns.lock.UnlockRequests
import com.shishir.appdns.ui.components.Pressable
import com.shishir.appdns.ui.components.ShieldMark
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Wraps every screen that can change configuration. Locked = nothing editable is shown. */
@Composable
fun LockGate(content: @Composable () -> Unit) {
    val ui by LockManager.ui.collectAsStateWithLifecycle()

    // 1 Hz while unlocked so the countdown is live and relocking is reflected immediately.
    LaunchedEffect(ui.mode) {
        while (LockManager.mode() == LockManager.Mode.UNLOCKED) {
            delay(1000)
            LockManager.tick()
        }
    }

    when (ui.mode) {
        LockManager.Mode.LOCKED -> LockedScreen(ui)
        LockManager.Mode.UNLOCKED -> Column(Modifier.fillMaxSize()) {
            UnlockedBanner(ui)
            Box(Modifier.weight(1f)) { content() }
        }
        LockManager.Mode.DISARMED -> content()
    }
}

@Composable
private fun LockedScreen(ui: LockManager.Ui) {
    Column(
        Modifier.fillMaxSize().padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        ShieldMark(false, Modifier.size(72.dp))
        Spacer(Modifier.height(20.dp))
        Text("Locked", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Rules, DNS profiles and settings can only be changed with your accountability partner's approval.",
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (ui.blocked > 0) {
            Spacer(Modifier.height(14.dp))
            Text(
                "${ui.blocked} blocked attempt${if (ui.blocked == 1) "" else "s"}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(24.dp))
        RequestAccess()
    }
}

@Composable
private fun RequestAccess() {
    val context = LocalContext.current
    val req by UnlockRequests.ui.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(Unit) { UnlockRequests.checkRelease(context) }
    var reason by remember { mutableStateOf("") }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    when (val r = req) {
        UnlockRequests.Ui.Sending, UnlockRequests.Ui.Waiting -> {
            CircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
            Text(
                if (r == UnlockRequests.Ui.Sending) "Sending your request…" else "Waiting for your partner to answer…",
                fontSize = 13.sp, color = muted, textAlign = TextAlign.Center
            )
            Text("The request stays valid for 15 minutes.", fontSize = 12.sp, color = muted, textAlign = TextAlign.Center)
        }
        else -> {
            when (r) {
                UnlockRequests.Ui.Declined -> Text("Your partner declined.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                UnlockRequests.Ui.Expired -> Text("The request expired without an answer.", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                is UnlockRequests.Ui.Failed -> Text(r.message, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                else -> {}
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it.take(120) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Reason (optional)") }
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = { UnlockRequests.request(context, reason) }, Modifier.fillMaxWidth()) {
                Text("Request access")
            }

            var code by remember { mutableStateOf("") }
            var codeMsg by remember { mutableStateOf<String?>(null) }
            var busy by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            Spacer(Modifier.height(24.dp))
            Text("Or use a one-time emergency code from your partner", fontSize = 12.sp, color = muted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.take(24) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Emergency code") }
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    busy = true
                    codeMsg = null
                    scope.launch {
                        val r = EmergencyCodes.redeem(context, code)
                        busy = false
                        when (r) {
                            is EmergencyCodes.Result.Success -> code = ""
                            EmergencyCodes.Result.Released -> code = ""
                            is EmergencyCodes.Result.Error -> codeMsg = r.message
                        }
                    }
                },
                enabled = !busy && code.isNotBlank(),
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (busy) "Checking…" else "Unlock with code") }
            codeMsg?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            }

            var confirmRelease by remember { mutableStateOf(false) }
            Spacer(Modifier.height(20.dp))
            TextButton(onClick = { confirmRelease = true }) {
                Text("Remove partner or reset lock…", fontSize = 12.sp, color = muted)
            }
            if (confirmRelease) {
                AlertDialog(
                    onDismissRequest = { confirmRelease = false },
                    title = { Text("Remove the lock?") },
                    text = {
                        Text(
                            "This asks your partner to remove the lock completely. Nothing changes unless they approve " +
                                "(or give you a removal code). Afterwards you can pair with a new partner."
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmRelease = false
                            UnlockRequests.request(context, "Remove the lock", UnlockRequests.KIND_RELEASE)
                        }) { Text("Ask my partner") }
                    },
                    dismissButton = { TextButton(onClick = { confirmRelease = false }) { Text("Cancel") } }
                )
            }
        }
    }
}

@Composable
private fun UnlockedBanner(ui: LockManager.Ui) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            "Unlocked · ${fmt(ui.remainingMs)} left",
            Modifier.weight(1f),
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp
        )
        Pressable(onClick = { LockManager.relock() }) {
            Text("Lock now", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}

private fun fmt(ms: Long): String {
    val t = (ms + 999) / 1000
    val h = t / 3600
    val m = (t % 3600) / 60
    val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
