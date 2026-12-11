package com.commando.app.ui.navigation

// AI assistance: Claude Code. Plays Stripe's part against the demo emulator's Stripe stand-in.
import com.google.firebase.functions.FirebaseFunctions
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals

internal const val ORDER_JOURNEY_FUNCTIONS_PORT = 5001
private const val FUNCTIONS_REGION = "europe-west6"
// Keep aligned with functions/src/emulator-stripe-provider.js.
private const val INTENT_COLLECTION = "emulatorStripePaymentIntents"
private const val SIGNATURE_ALGORITHM = "HmacSHA256"
private const val MILLIS_PER_SECOND = 1_000

/** The client's callable Functions, routed to the emulator like its Auth and Firestore. */
internal fun OrderJourneyFirebaseClient.emulatorFunctions(host: String): FirebaseFunctions =
    FirebaseFunctions.getInstance(app, FUNCTIONS_REGION).apply {
      useEmulator(host, ORDER_JOURNEY_FUNCTIONS_PORT)
    }

/**
 * Does what Stripe does once the requester completes PaymentSheet: the intent succeeds, then Stripe
 * posts a signed `payment_intent.succeeded` event to the production webhook.
 */
internal class EmulatorStripe(private val host: String, private val webhookSecret: String) {

  fun completePayment(clientSecret: String) {
    val id = clientSecret.substringBefore("_secret_")
    val intent = readIntent(id)
    val amount = intent.getLong("amount")
    succeed(id, amount)
    val event =
        JSONObject()
            .put("id", "evt_${UUID.randomUUID().toString().replace("-", "")}")
            .put("object", "event")
            .put("livemode", false)
            .put("type", "payment_intent.succeeded")
            .put(
                "data",
                JSONObject()
                    .put(
                        "object",
                        intent.put("status", "succeeded").put("amount_received", amount),
                    ),
            )
    assertEquals(HttpURLConnection.HTTP_NO_CONTENT, postSigned(event.toString()))
  }

  private fun readIntent(id: String): JSONObject =
      request("GET", intentUrl(id), null).let {
        plainFields(JSONObject(it).getJSONObject("fields"))
      }

  private fun succeed(id: String, amount: Long) {
    val fields =
        JSONObject()
            .put("status", JSONObject().put("stringValue", "succeeded"))
            .put("amount_received", JSONObject().put("integerValue", amount.toString()))
    request(
        "PATCH",
        intentUrl(id) + "?updateMask.fieldPaths=status&updateMask.fieldPaths=amount_received",
        JSONObject().put("fields", fields).toString(),
    )
  }

  private fun intentUrl(id: String) =
      "http://$host:$ORDER_JOURNEY_FIRESTORE_PORT/v1/projects/$ORDER_JOURNEY_PROJECT" +
          "/databases/(default)/documents/$INTENT_COLLECTION/$id"

  /** Admin access is confined to the demo emulator; the rules deny clients this collection. */
  private fun request(method: String, url: String, body: String?): String {
    val connection = open(url)
    try {
      connection.requestMethod = method
      connection.setRequestProperty("Authorization", "Bearer owner")
      body?.let { write(connection, it) }
      assertEquals("$method $url", HttpURLConnection.HTTP_OK, connection.responseCode)
      return connection.inputStream.bufferedReader().use { it.readText() }
    } finally {
      connection.disconnect()
    }
  }

  private fun postSigned(payload: String): Int {
    val url = "http://$host:$ORDER_JOURNEY_FUNCTIONS_PORT/$ORDER_JOURNEY_PROJECT/$FUNCTIONS_REGION"
    val connection = open("$url/stripePaymentWebhook")
    try {
      connection.requestMethod = "POST"
      connection.setRequestProperty("Stripe-Signature", signature(payload))
      write(connection, payload)
      return connection.responseCode
    } finally {
      connection.disconnect()
    }
  }

  /** Stripe's scheme: `v1` is the HMAC-SHA256 of `timestamp.payload` with the endpoint secret. */
  private fun signature(payload: String): String {
    val timestamp = System.currentTimeMillis() / MILLIS_PER_SECOND
    val mac = Mac.getInstance(SIGNATURE_ALGORITHM)
    mac.init(SecretKeySpec(webhookSecret.toByteArray(), SIGNATURE_ALGORITHM))
    val digest = mac.doFinal("$timestamp.$payload".toByteArray())
    return "t=$timestamp,v1=" + digest.joinToString("") { "%02x".format(it) }
  }

  private fun open(url: String) =
      (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = ORDER_JOURNEY_WAIT_MILLIS.toInt()
        readTimeout = ORDER_JOURNEY_WAIT_MILLIS.toInt()
      }

  private fun write(connection: HttpURLConnection, body: String) {
    connection.doOutput = true
    connection.setRequestProperty("Content-Type", "application/json")
    connection.outputStream.use { it.write(body.toByteArray()) }
  }
}

/** Firestore REST typed values back to the plain JSON the Stripe stand-in stored. */
private fun plainFields(fields: JSONObject): JSONObject =
    JSONObject().apply { fields.keys().forEach { put(it, plain(fields.getJSONObject(it))) } }

private fun plain(value: JSONObject): Any =
    when {
      value.has("stringValue") -> value.getString("stringValue")
      value.has("integerValue") -> value.getString("integerValue").toLong()
      value.has("booleanValue") -> value.getBoolean("booleanValue")
      value.has("nullValue") -> JSONObject.NULL
      value.has("mapValue") ->
          plainFields(value.getJSONObject("mapValue").optJSONObject("fields") ?: JSONObject())
      value.has("arrayValue") ->
          JSONArray().apply {
            val values = value.getJSONObject("arrayValue").optJSONArray("values") ?: JSONArray()
            for (index in 0 until values.length()) put(plain(values.getJSONObject(index)))
          }
      else -> error("Unsupported Firestore value: $value")
    }
