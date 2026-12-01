package com.commando.app

// AI assistance: OpenAI Codex (#484).
import android.app.Application
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.functions.FirebaseFunctions

/**
 * Connects the separate local APK to the Mac's Firebase emulators before screens access Firebase.
 */
class LocalFirebaseApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    check(FirebaseApp.getInstance().options.projectId == PROJECT_ID)
    FirebaseAuth.getInstance().useEmulator(HOST, AUTH_PORT)
    FirebaseFirestore.getInstance().useEmulator(HOST, FIRESTORE_PORT)
    FirebaseFunctions.getInstance(FUNCTIONS_REGION).useEmulator(HOST, FUNCTIONS_PORT)
  }

  private companion object {
    const val PROJECT_ID = "demo-commando"
    const val HOST = "10.0.2.2"
    const val AUTH_PORT = 49199
    const val FIRESTORE_PORT = 49180
    const val FUNCTIONS_PORT = 49101
    const val FUNCTIONS_REGION = "europe-west6"
  }
}
