package com.shishir.appdns.shared

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source

/** Google's clock, read through a write + forced server read. Fails when offline (callers fail closed). */
object ServerTime {
    suspend fun now(pairId: String): Long {
        val ref = FirebaseFirestore.getInstance().collection("pairs").document(pairId)
        ref.update("lastSeenAt", FieldValue.serverTimestamp()).await()
        val snap = ref.get(Source.SERVER).await()
        return snap.getTimestamp("lastSeenAt")?.toDate()?.time ?: throw PairingException("Could not read the server time.")
    }
}
