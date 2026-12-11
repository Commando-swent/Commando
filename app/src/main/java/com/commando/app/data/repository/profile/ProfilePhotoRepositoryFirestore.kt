package com.commando.app.data.repository.profile

// AI assistance: Claude Code (#464, #542, #579).
import android.content.ContentResolver
import com.commando.app.data.cache.FirestoreWriteGate
import com.commando.app.data.repository.common.PhotoEncoder
import com.commando.app.model.ProfilePhotoSource
import com.commando.app.model.authentication.AuthRepository
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await

/**
 * Private Firestore photos, encoded by [PhotoEncoder] on the injected IO dispatcher. The activity
 * keeps this repository across accounts, so [firestore] is resolved on each call: the sign-out
 * cache purge replaces the instance (#464). Writes go through [writes], so a save cannot add a
 * write the sign-out purge would erase (#542).
 */
class ProfilePhotoRepositoryFirestore(
    resolver: ContentResolver,
    private val auth: AuthRepository,
    private val firestore: () -> FirebaseFirestore = FirebaseFirestore::getInstance,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val writes: FirestoreWriteGate = FirestoreWriteGate.process,
) : ProfilePhotoRepository {
  private val encoder = PhotoEncoder(resolver, ioDispatcher)

  private fun document(userId: String) = firestore().collection("profilePhotos").document(userId)

  private fun checkSession(userId: String) = check(auth.currentUser?.uid == userId)

  override suspend fun load(userId: String): ByteArray? {
    checkSession(userId)
    val bytes = document(userId).get(Source.SERVER).await().getBlob("photo")?.toBytes()
    checkSession(userId)
    return bytes
  }

  override suspend fun save(userId: String, source: ProfilePhotoSource?): ByteArray? {
    checkSession(userId)
    val bytes = source?.let { encoder.encode(it) }
    checkSession(userId)
    // Resolved outside the gate, which only hands the write to the SDK (#542).
    val document = document(userId)
    // The sign-out purge may have started during the encoding: the gate decides (#542).
    writes
        .enqueue {
          if (bytes == null) document.delete()
          else
              document.set(
                  mapOf(
                      "photo" to Blob.fromBytes(bytes),
                      "updatedAt" to FieldValue.serverTimestamp(),
                  )
              )
        }
        .await()
    checkSession(userId)
    return bytes
  }

  companion object {
    const val MAX_BYTES = PhotoEncoder.MAX_BYTES
  }
}
