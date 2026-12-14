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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shishir.appdns.BuildConfig
import com.shishir.appdns.lock.LockManager
import com.shishir.appdns.ui.components.Pressable
import com.shishir.appdns.ui.components.ShieldMark
import kotlinx.coroutines.delay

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
        if (BuildConfig.LOCK_DEBUG_UNLOCK) {
            Spacer(Modifier.height(28.dp))
            Pressable(
                onClick = { LockManager.grant(5 * 60_000L, "test-${System.currentTimeMillis()}") },
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Text(
                    "TEST BUILD · Unlock for 5 minutes",
                    Modifier.padding(16.dp).fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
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
