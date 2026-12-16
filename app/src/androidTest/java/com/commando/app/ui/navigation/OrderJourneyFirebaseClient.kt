package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex; verified campus accounts (#529) and the legacy checkout window
// (#765): Claude Code.
import androidx.test.platform.app.InstrumentationRegistry
import com.commando.app.data.repository.catalogue.productSearchTerms
import com.commando.app.model.Order
import com.commando.app.model.Product
import com.commando.app.model.totalCents
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue

/**
 * Placeholder key, not a credential. The debug APK includes Firebase Instance ID, which rejects a
 * callable Functions request unless the key matches Firebase's format: "A" and 38 more characters.
 */
private const val EMULATOR_API_KEY = "Afake-emulator-api-key-not-a-secret0000"

/**
 * Isolated named client; all SDK calls target the explicitly supplied emulator, never production.
 */
internal data class OrderJourneyFirebaseClient(
    val app: FirebaseApp,
    val auth: FirebaseAuth,
    val firestore: FirebaseFirestore,
)

/** Shares the persistent-order journeys' emulator configuration and disables disk-cache reuse. */
/** [name] lets a test reopen the same app, whose signed-in user Firebase restores from disk. */
internal fun orderJourneyClient(
    host: String,
    name: String = "orders-${UUID.randomUUID()}",
): OrderJourneyFirebaseClient {
  val app =
      FirebaseApp.initializeApp(
          InstrumentationRegistry.getInstrumentation().targetContext,
          FirebaseOptions.Builder()
              .setProjectId(ORDER_JOURNEY_PROJECT)
              .setApplicationId("1:123456789:android:orders-emulator")
              .setApiKey(EMULATOR_API_KEY)
              .build(),
          name,
      )
  val auth = FirebaseAuth.getInstance(app).apply { useEmulator(host, ORDER_JOURNEY_AUTH_PORT) }
  val firestore =
      FirebaseFirestore.getInstance(app).apply {
        firestoreSettings =
            FirebaseFirestoreSettings.Builder()
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()
        useEmulator(host, ORDER_JOURNEY_FIRESTORE_PORT)
      }
  return OrderJourneyFirebaseClient(app, auth, firestore)
}

/** Signs in a new verified campus account, as the app and write rules require (#529). */
internal suspend fun FirebaseAuth.signInCampusUser(
    email: String = "journey-${UUID.randomUUID()}@epfl.ch",
    password: String = UUID.randomUUID().toString(),
): String {
  val uid = checkNotNull(createUserWithEmailAndPassword(email, password).await().user).uid
  markEmailVerified(uid)
  // Signing in again as the same uid does not notify auth state listeners, so a running app
  // would keep the unverified user: sign out first.
  signOut()
  signInWithEmailAndPassword(email, password).await()
  return uid
}

/** Confirms the account's email as the Auth emulator owner, like opening the emailed link. */
internal fun markEmailVerified(uid: String) {
  val host = InstrumentationRegistry.getArguments().getString("firebaseEmulatorHost")
  val path = "identitytoolkit.googleapis.com/v1/accounts:update?key=fake"
  val connection = URL("http://$host:$ORDER_JOURNEY_AUTH_PORT/$path").openConnection()
  (connection as HttpURLConnection).run {
    setRequestProperty("Authorization", "Bearer owner")
    setRequestProperty("Content-Type", "application/json")
    doOutput = true
    outputStream.use { it.write("""{"localId":"$uid","emailVerified":true}""".toByteArray()) }
    assertTrue("Verification failed: $responseCode", responseCode in 200..299)
    disconnect()
  }
}

internal const val ORDER_JOURNEY_PROJECT = "demo-commando"
// Keep aligned with firebase.json, also used by the existing CI connectedCheck invocation.
internal const val ORDER_JOURNEY_AUTH_PORT = 9099
internal const val ORDER_JOURNEY_FIRESTORE_PORT = 8080

internal const val ORDER_JOURNEY_WAIT_MILLIS = 15_000L
private const val CURRENCY_SCALE = 2

/** Seeds importer-owned catalogue data on the explicitly opted-in demo emulator. */
internal fun catalogueFixture(host: String, storeId: String, id: String, product: Product?) {
  val fields = product?.let {
    JSONObject()
        .put("id", stringField(it.id))
        .put("name", stringField(it.name))
        .put(
            "price",
            JSONObject()
                .put(
                    "doubleValue",
                    it.priceCents.toBigDecimal().movePointLeft(CURRENCY_SCALE).toDouble(),
                ),
        )
        .put("removed_at", JSONObject().put("nullValue", JSONObject.NULL))
        .put(
            "search_prefixes",
            JSONObject()
                .put(
                    "mapValue",
                    JSONObject()
                        .put(
                            "fields",
                            JSONObject().apply {
                              requireNotNull(productSearchTerms(it.name)).forEach { term ->
                                put(term, JSONObject().put("booleanValue", true))
                              }
                            },
                        ),
                ),
        )
  }
  firestoreFixture(host, "stores/$storeId/products/$id", fields)
}

/** Supplies the state normally written by the agreement, Stripe webhook and settlement backend. */
internal fun stripeHandoffFixture(host: String, order: Order) {
  val orderId = order.id
  val amount = order.totalCents
  val revision = integerField(order.revision.toLong())
  fun confirmedFields() =
      JSONObject()
          .put("orderId", stringField(orderId))
          .put("requesterId", stringField(order.requesterId))
          .put("status", stringField("CONFIRMED"))

  firestoreFixture(
      host,
      "orders/$orderId?updateMask.fieldPaths=agreedTerms&updateMask.fieldPaths=paymentProvider",
      JSONObject()
          .put("paymentProvider", stringField("stripe"))
          .put(
              "agreedTerms",
              JSONObject()
                  .put(
                      "mapValue",
                      JSONObject().put("fields", JSONObject().put("revision", revision)),
                  ),
          ),
  )
  firestoreFixture(
      host,
      "orderSettlements/$orderId",
      confirmedFields()
          .put("termsRevision", revision)
          .put("capturedCents", integerField(amount))
          .put("refundedCents", integerField(0))
          .put("finalAmountCents", integerField(amount)),
  )
  firestoreFixture(
      host,
      "payments/$orderId",
      confirmedFields()
          .put("amountCents", integerField(amount))
          .put("method", stringField("CARD"))
          .put("provider", stringField("stripe")),
  )
}

private fun stringField(value: String) = JSONObject().put("stringValue", value)

private fun integerField(value: Long) = JSONObject().put("integerValue", value.toString())

internal fun firestoreFields(values: Map<String, Any>): JSONObject =
    JSONObject().apply { values.forEach { (key, value) -> put(key, field(value)) } }

private fun field(value: Any): JSONObject =
    when (value) {
      is String -> stringField(value)
      is Boolean -> JSONObject().put("booleanValue", value)
      is Int -> integerField(value.toLong())
      is Instant -> JSONObject().put("timestampValue", value.toString())
      is Map<*, *> ->
          JSONObject()
              .put(
                  "mapValue",
                  JSONObject()
                      .put(
                          "fields",
                          JSONObject().apply {
                            value.forEach { (key, child) -> put(key as String, field(child!!)) }
                          },
                      ),
              )
      is List<*> ->
          JSONObject()
              .put(
                  "arrayValue",
                  JSONObject().put("values", JSONArray(value.map { field(it!!) })),
              )
      else -> error("Unsupported fixture field")
    }

/**
 * Opens the administrator's legacy checkout window (`stripeRequired: false`) for journeys that
 * accept orders through the SDK and pay with the simulation. Closing it deletes the config, which
 * restores the production default where the rules require Stripe.
 */
internal fun setLegacyCheckoutWindow(host: String, open: Boolean) =
    firestoreFixture(
        host,
        "paymentConfig/checkout",
        if (open) firestoreFields(mapOf("stripeRequired" to false)) else null,
    )

/** Admin fixture writes are confined to the demo emulator. */
internal fun firestoreFixture(host: String, document: String, fields: JSONObject?) {
  val url =
      URL(
          "http://$host:$ORDER_JOURNEY_FIRESTORE_PORT/v1/projects/$ORDER_JOURNEY_PROJECT/databases/(default)/documents/$document"
      )
  val connection = url.openConnection() as HttpURLConnection
  try {
    connection.requestMethod = if (fields == null) "DELETE" else "PATCH"
    connection.setRequestProperty("Authorization", "Bearer owner")
    connection.connectTimeout = ORDER_JOURNEY_WAIT_MILLIS.toInt()
    connection.readTimeout = ORDER_JOURNEY_WAIT_MILLIS.toInt()
    if (fields != null) {
      connection.doOutput = true
      connection.setRequestProperty("Content-Type", "application/json")
      connection.outputStream.use {
        it.write(JSONObject().put("fields", fields).toString().toByteArray())
      }
    }
    assertTrue(
        "Firestore fixture request for $document failed: ${connection.responseCode}",
        connection.responseCode in 200..299,
    )
  } finally {
    connection.disconnect()
  }
}
