package com.shishir.appdns.shared

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Best-effort wake-up push to the other phone via the Cloudflare relay. Carries no secrets. */
object Relay {
    private const val ENDPOINT = "https://appdns-relay.mujtahidpersonal01.workers.dev/notify"

    suspend fun notify(pairId: String, to: String, type: String, ref: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
                ?: return@withContext false
            val conn = URL(ENDPOINT).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = 5000
                conn.readTimeout = 5000
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Content-Type", "application/json")
                val body = JSONObject().put("pairId", pairId).put("to", to).put("type", type).put("ref", ref).toString()
                conn.outputStream.use { it.write(body.toByteArray()) }
                conn.responseCode in 200..299
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            false
        }
    }
}

/** Keeps this phone's FCM token on the pairing document so the relay can reach it. */
object TokenSync {
    suspend fun upload(ctx: Context, storage: PairingStorage, field: String) {
        val rec = storage.load() ?: return
        Backend.ensureSignedIn()
        val token = FirebaseMessaging.getInstance().token.await()
        val prefs = ctx.applicationContext.getSharedPreferences("appdns_fcm", Context.MODE_PRIVATE)
        if (prefs.getString(field, null) == token) return
        FirebaseFirestore.getInstance().collection("pairs").document(rec.pairId).update(field, token).await()
        prefs.edit().putString(field, token).apply()
    }
}
