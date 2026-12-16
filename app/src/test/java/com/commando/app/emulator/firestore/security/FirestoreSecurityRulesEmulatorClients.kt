package com.commando.app.emulator.firestore.security

// AI assistance: Claude Code for updateDocumentAsOwner (#233), moveOpenOrderCount (#449) and
// verified campus accounts (#529), and the legacy checkout window fixture (#765).
import com.commando.app.data.repository.parseEmulatorHostAndPort
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.WriteBatch
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.robolectric.RuntimeEnvironment

/** Adds the trip counter move the rules require with an order creation (+1) or settlement (-1). */
internal fun WriteBatch.moveOpenOrderCount(
    client: EmulatorClient,
    tripId: String,
    orderId: String,
    delta: Long,
) {
  set(
      client.firestore.collection("trips").document(tripId),
      mapOf("openOrderCount" to FieldValue.increment(delta)),
      SetOptions.merge(),
  )
  set(
      client.firestore.collection("tripOrderCounterWrites").document(tripId),
      mapOf("lastOrderId" to orderId),
  )
}

/** Runs [test] with one client per configuration, signed in as a verified campus user if `true`. */
internal suspend fun withClients(
    vararg configurations: Pair<String, Boolean>,
    firestoreEndpointOverride: Pair<String, Int>? = null,
    test: suspend (List<EmulatorClient>) -> Unit,
) {
  val (firestoreEndpoint, authEndpoint) = requireEmulatorEndpoints()
  // Most suites exercise legacy SDK acceptance and simulated payments, which the rules deny unless
  // an administrator reopens the window; tests of the default remove this config themselves.
  setLegacyCheckoutWindow(open = true)
  val clients = mutableListOf<EmulatorClient>()
  try {
    configurations.mapTo(clients) { (name, authenticate) ->
      createClient(name, firestoreEndpointOverride ?: firestoreEndpoint, authEndpoint, authenticate)
    }
    test(clients)
  } finally {
    clients.asReversed().forEach { it.close() }
  }
}

internal suspend fun assertPermissionDenied(
    description: String = "operation",
    operation: suspend () -> Unit,
) {
  try {
    operation()
    fail("Expected Firestore security rules to deny $description")
  } catch (exception: FirebaseFirestoreException) {
    assertEquals(
        "Unexpected result for $description",
        FirebaseFirestoreException.Code.PERMISSION_DENIED,
        exception.code,
    )
  }
}

// AI assistance: OpenAI Codex (#387). Keep direct SDK fixtures on the atomic delivery contract.
internal fun WriteBatch.recordDelivery(
    client: EmulatorClient,
    id: String,
    ownerId: String,
    witnessOrderId: String? = id,
    tripId: String? = null,
) {
  update(client.firestore.collection("orders").document(id), "status", "DELIVERED")
  tripId?.let { moveOpenOrderCount(client, it, id, -1) }
  set(
      client.firestore.collection("reliabilitySummaries").document(ownerId),
      mapOf(
          "completedCount" to FieldValue.increment(1L),
          "lateCancellationCount" to FieldValue.increment(0L),
      ),
      SetOptions.merge(),
  )
  if (witnessOrderId != null) {
    set(
        client.firestore.collection("reliabilitySummaryWrites").document(ownerId),
        mapOf("lastOrderId" to witnessOrderId),
    )
  }
}

/** Seeds the trusted records normally created by the signed Stripe webhook and handoff callable. */
internal suspend fun seedStripeHandoffPayment(
    requester: EmulatorClient,
    orderId: String,
    refundedCents: Long = 0,
    settlementStatus: String = "CONFIRMED",
) {
  val order = requester.firestore.collection("orders").document(orderId).get(Source.SERVER).await()
  val requesterId = requireNotNull(order.getString("requesterId"))
  val revision = order.getLong("revision") ?: 0L
  val items = requireNotNull(order.get("items") as? List<*>)
  val total =
      requireNotNull(order.getLong("commissionCents")) +
          items.sumOf { line ->
            val item = line as Map<*, *>
            (item["unitPriceCents"] as Long) * (item["quantity"] as Long)
          }
  updateDocumentAsOwner(
      "orders/$orderId",
      mapOf("paymentProvider" to "stripe", "agreedTerms" to mapOf("revision" to revision)),
  )
  createDocumentAsOwner(
      "orderSettlements",
      orderId,
      mapOf(
          "orderId" to orderId,
          "requesterId" to requesterId,
          "termsRevision" to revision,
          "status" to settlementStatus,
          "capturedCents" to total,
          "refundedCents" to refundedCents,
          "finalAmountCents" to total - refundedCents,
      ),
  )
  createDocumentAsOwner(
      "payments",
      orderId,
      mapOf(
          "orderId" to orderId,
          "requesterId" to requesterId,
          "amountCents" to total,
          "method" to "CARD",
          "provider" to "stripe",
          "status" to "CONFIRMED",
      ),
  )
}

/**
 * Creates `[collectionPath]/[documentId]` as the emulator owner, bypassing the security rules, for
 * documents that clients may not write.
 */
internal fun createDocumentAsOwner(
    collectionPath: String,
    documentId: String,
    fields: Map<String, Any?>,
) =
    firestoreOwnerRequest(
        "POST",
        "$collectionPath?documentId=$documentId",
        JSONObject().put("fields", fields.toFirestoreFields()),
    )

/**
 * Overwrites only [fields] of the existing document at [documentPath] as the emulator owner,
 * bypassing the security rules, to seed states that clients may no longer write.
 */
internal fun updateDocumentAsOwner(documentPath: String, fields: Map<String, Any?>) {
  val write =
      JSONObject()
          .put(
              "update",
              JSONObject()
                  .put("name", "$DOCUMENTS_PATH/$documentPath")
                  .put("fields", fields.toFirestoreFields()),
          )
          .put("updateMask", JSONObject().put("fieldPaths", JSONArray(fields.keys.toList())))
          .put("currentDocument", JSONObject().put("exists", true))
  firestoreOwnerRequest("POST", ":commit", JSONObject().put("writes", JSONArray().put(write)))
}

/**
 * Creates or replaces the whole document at [documentPath] as the emulator owner, bypassing the
 * security rules.
 */
internal fun setDocumentAsOwner(documentPath: String, fields: Map<String, Any?>) {
  val write =
      JSONObject()
          .put(
              "update",
              JSONObject()
                  .put("name", "$DOCUMENTS_PATH/$documentPath")
                  .put("fields", fields.toFirestoreFields()),
          )
  firestoreOwnerRequest("POST", ":commit", JSONObject().put("writes", JSONArray().put(write)))
}

/**
 * Sets the administrator's `paymentConfig/checkout` flag: [open] allows legacy SDK acceptance and
 * simulated checkout (`stripeRequired: false`); otherwise Stripe is required.
 */
internal fun setLegacyCheckoutWindow(open: Boolean) =
    setDocumentAsOwner(CHECKOUT_CONFIG_PATH, mapOf("stripeRequired" to !open))

internal const val CHECKOUT_CONFIG_PATH = "paymentConfig/checkout"

/** Deletes the document at [documentPath] as the emulator owner, bypassing the security rules. */
internal fun deleteDocumentAsOwner(documentPath: String) =
    firestoreOwnerRequest("DELETE", documentPath, body = null)

internal data class EmulatorClient(
    val app: FirebaseApp,
    val auth: FirebaseAuth,
    val firestore: FirebaseFirestore,
) {
  suspend fun close() {
    auth.signOut()
    firestore.terminate().await()
    app.delete()
  }
}

private fun requireEmulatorEndpoints(): Pair<Pair<String, Int>, Pair<String, Int>> {
  val firestoreAddress = System.getenv(FIRESTORE_EMULATOR_HOST_ENVIRONMENT_VARIABLE)
  val authAddress = System.getenv(FIREBASE_AUTH_EMULATOR_HOST_ENVIRONMENT_VARIABLE)
  assumeTrue(
      "Start both the Firestore and Auth emulators to run production rules tests",
      !firestoreAddress.isNullOrBlank() && !authAddress.isNullOrBlank(),
  )
  return checkNotNull(firestoreAddress).parseEmulatorHostAndPort() to
      checkNotNull(authAddress).parseEmulatorHostAndPort()
}

private suspend fun createClient(
    name: String,
    firestoreEndpoint: Pair<String, Int>,
    authEndpoint: Pair<String, Int>,
    authenticate: Boolean = false,
): EmulatorClient {
  val app = createFirebaseApp(name)
  val auth = FirebaseAuth.getInstance(app)
  auth.useEmulator(authEndpoint.first, authEndpoint.second)
  if (authenticate) {
    auth.signInNewUser()
  }
  val firestore = FirebaseFirestore.getInstance(app)
  firestore.firestoreSettings =
      FirebaseFirestoreSettings.Builder()
          .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
          .build()
  firestore.useEmulator(firestoreEndpoint.first, firestoreEndpoint.second)
  return EmulatorClient(app, auth, firestore)
}

/**
 * Creates an Auth emulator account, verified unless [verified] is false (writes need a verified
 * campus email, #529), as the emulator owner, and signs it in with an unsigned custom token: the
 * SDK's email sign-in waits on the main looper. Returns the new user's ID.
 */
internal suspend fun FirebaseAuth.signInNewUser(
    email: String = "user-${UUID.randomUUID()}@epfl.ch",
    verified: Boolean = true,
): String {
  val account =
      JSONObject()
          .put("email", email)
          .put("password", "emulator-password")
          .put("emailVerified", verified)
  val (host, port) =
      checkNotNull(System.getenv(FIREBASE_AUTH_EMULATOR_HOST_ENVIRONMENT_VARIABLE))
          .parseEmulatorHostAndPort()
  val signUp = URL("http://$host:$port/identitytoolkit.googleapis.com/v1/accounts:signUp?key=fake")
  val uid = JSONObject(ownerRequest("POST", signUp, account)).getString("localId")
  signInExistingUser(uid)
  return uid
}

private suspend fun FirebaseAuth.signInExistingUser(uid: String) {
  val audience =
      "https://identitytoolkit.googleapis.com/google.identity.identitytoolkit.v1.IdentityToolkit"
  val claims = JSONObject().put("uid", uid).put("aud", audience)
  val token =
      listOf(JSONObject().put("alg", "none"), claims).joinToString(".", postfix = ".") {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it.toString().toByteArray())
      }
  signInWithCustomToken(token).await()
}

private fun createFirebaseApp(name: String): FirebaseApp {
  val options =
      FirebaseOptions.Builder()
          .setApplicationId("1:123456789:android:firestore-rules-test")
          .setApiKey("fake-api-key")
          .setProjectId(PROJECT_ID)
          .build()
  return FirebaseApp.initializeApp(
      RuntimeEnvironment.getApplication(),
      options,
      "firestore-rules-$name-${UUID.randomUUID()}",
  )
}

private fun firestoreOwnerRequest(method: String, path: String, body: JSONObject?) {
  val (host, port) =
      checkNotNull(System.getenv(FIRESTORE_EMULATOR_HOST_ENVIRONMENT_VARIABLE))
          .parseEmulatorHostAndPort()
  // A leading ':' targets a method of the documents resource, e.g. ":commit".
  val separator = if (path.startsWith(":")) "" else "/"
  ownerRequest(method, URL("http://$host:$port/v1/$DOCUMENTS_PATH$separator$path"), body)
}

private fun ownerRequest(method: String, url: URL, body: JSONObject?): String {
  val connection = url.openConnection() as HttpURLConnection
  try {
    connection.requestMethod = method
    connection.connectTimeout = OWNER_REQUEST_TIMEOUT_MS
    connection.readTimeout = OWNER_REQUEST_TIMEOUT_MS
    // The emulator accepts this fixed admin token; it is not a secret.
    connection.setRequestProperty("Authorization", "Bearer owner")
    if (body != null) {
      connection.doOutput = true
      connection.setRequestProperty("Content-Type", "application/json")
      connection.outputStream.use { it.write(body.toString().toByteArray()) }
    }
    val code = connection.responseCode
    check(code in 200..299) { "Emulator $method ${url.path} failed (HTTP $code)." }
    return connection.inputStream.bufferedReader().use { it.readText() }
  } finally {
    connection.disconnect()
  }
}

/** Encodes [this] in the Firestore REST format for the values that the tests store. */
private fun Map<String, Any?>.toFirestoreFields(): JSONObject =
    JSONObject().also { fields ->
      forEach { (name, value) -> fields.put(name, value.toFirestoreValue()) }
    }

private fun Any?.toFirestoreValue(): JSONObject =
    when (this) {
      null -> JSONObject().put("nullValue", JSONObject.NULL)
      is Boolean -> JSONObject().put("booleanValue", this)
      is String -> JSONObject().put("stringValue", this)
      is Timestamp ->
          JSONObject()
              .put(
                  "timestampValue",
                  java.time.Instant.ofEpochSecond(seconds, nanoseconds.toLong()).toString(),
              )
      is Int,
      is Long -> JSONObject().put("integerValue", toString())
      is Number -> JSONObject().put("doubleValue", toDouble())
      is List<*> ->
          JSONObject()
              .put(
                  "arrayValue",
                  JSONObject().put("values", JSONArray(map { it.toFirestoreValue() })),
              )
      is Map<*, *> ->
          JSONObject()
              .put(
                  "mapValue",
                  JSONObject()
                      .put("fields", entries.associate { (k, v) -> "$k" to v }.toFirestoreFields()),
              )
      else -> error("Unsupported Firestore test value: $this")
    }

private const val PROJECT_ID = "demo-commando"
private const val DOCUMENTS_PATH = "projects/$PROJECT_ID/databases/(default)/documents"
private const val OWNER_REQUEST_TIMEOUT_MS = 10_000
private const val FIRESTORE_EMULATOR_HOST_ENVIRONMENT_VARIABLE = "FIRESTORE_EMULATOR_HOST"
private const val FIREBASE_AUTH_EMULATOR_HOST_ENVIRONMENT_VARIABLE = "FIREBASE_AUTH_EMULATOR_HOST"

/**
 * Uses fresh SDK connections for the same UID and valid fixture, avoiding an existing Firestore
 * stream's cached token. Rejects unverified campus and verified non-campus tokens, then allows a
 * verified campus token. Only the account's email and verification flag change.
 */
internal suspend fun assertCampusWriteRequiresEligibility(
    client: EmulatorClient,
    write: suspend (EmulatorClient) -> Unit,
) {
  val user = checkNotNull(client.auth.currentUser)
  val email = checkNotNull(user.email)
  val host = checkNotNull(System.getenv(FIREBASE_AUTH_EMULATOR_HOST_ENVIRONMENT_VARIABLE))
  fun account(address: String, verified: Boolean) {
    ownerRequest(
        "POST",
        URL("http://$host/identitytoolkit.googleapis.com/v1/accounts:update?key=fake"),
        JSONObject().put("localId", user.uid).put("email", address).put("emailVerified", verified),
    )
  }
  try {
    withClients("unverified" to false, "non-campus" to false, "eligible" to false) { clients ->
      val cases =
          listOf(email to false, "outsider-${UUID.randomUUID()}@gmail.com" to true, email to true)
      for ((index, actor) in clients.withIndex()) {
        val (address, verified) = cases[index]
        account(address, verified)
        actor.auth.signInExistingUser(user.uid)
        val claims = actor.auth.currentUser!!.getIdToken(false).await().claims
        assertEquals(address, claims["email"])
        assertEquals(verified, claims["email_verified"])
        // Bind the write stream to the token whose campus claims were just checked.
        actor.firestore.disableNetwork().await()
        actor.firestore.enableNetwork().await()
        if (index == 2) write(actor)
        else assertPermissionDenied("campus eligibility case $index") { write(actor) }
      }
    }
  } finally {
    account(email, true)
  }
}
