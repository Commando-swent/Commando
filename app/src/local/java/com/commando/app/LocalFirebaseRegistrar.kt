package com.commando.app

// AI assistance: OpenAI Codex (#484).
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.firebase.components.Component
import com.google.firebase.components.ComponentRegistrar
import com.google.firebase.iid.internal.FirebaseInstanceIdInternal

/** Satisfies the Functions SDK's optional push-token use without starting remote registration. */
class LocalFirebaseRegistrar : ComponentRegistrar {
  override fun getComponents(): List<Component<*>> =
      listOf(Component.of(LocalInstanceId, FirebaseInstanceIdInternal::class.java))

  private object LocalInstanceId : FirebaseInstanceIdInternal {
    override fun getId(): String? = null

    override fun getToken(): String? = null

    override fun getTokenTask(): Task<String> = Tasks.forResult(null)

    override fun deleteToken(senderId: String, scope: String) = Unit

    override fun addNewTokenListener(listener: FirebaseInstanceIdInternal.NewTokenListener) = Unit
  }
}
