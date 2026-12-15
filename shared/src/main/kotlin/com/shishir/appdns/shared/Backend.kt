package com.shishir.appdns.shared

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}

fun DocumentReference.docFlow(): Flow<DocumentSnapshot?> = callbackFlow {
    val reg = addSnapshotListener { snap, err -> if (err != null) close(err) else trySend(snap) }
    awaitClose { reg.remove() }
}

object Backend {
    /** Anonymous Firebase sign-in: no accounts, no personal data. Returns the uid. */
    suspend fun ensureSignedIn(): String {
        val auth = FirebaseAuth.getInstance()
        auth.currentUser?.let { return it.uid }
        return auth.signInAnonymously().await().user?.uid ?: throw PairingException("Sign-in failed.")
    }

    /** Runs a network step with a deadline and turns failures into readable messages. */
    suspend fun <T> net(timeoutMs: Long = 20_000, block: suspend () -> T): T = try {
        withTimeout(timeoutMs) { block() }
    } catch (_: TimeoutCancellationException) {
        throw PairingException("Can't reach the server. Check the internet connection and try again.")
    } catch (e: PairingException) {
        throw e
    } catch (e: Exception) {
        throw PairingException(friendly(e))
    }

    fun friendly(e: Exception): String {
        val m = e.message ?: e.javaClass.simpleName
        return when {
            m.contains("PERMISSION_DENIED", true) || m.contains("insufficient permissions", true) ->
                "The server refused the request (Firestore rules not published, or the code was already used)."
            m.contains("ADMIN_ONLY", true) || m.contains("operation-not-allowed", true) ->
                "Anonymous sign-in is not enabled in Firebase Authentication."
            else -> m
        }
    }

    fun androidId(context: Context): String =
        android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: ""
}
