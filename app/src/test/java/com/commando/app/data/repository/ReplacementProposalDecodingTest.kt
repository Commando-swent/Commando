package com.commando.app.data.repository

// AI assistance: Claude Code.
import com.commando.app.data.repository.orders.toReplacementProposal
import com.commando.app.model.MAX_REPLACEMENT_NAME_LENGTH
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import io.mockk.every
import io.mockk.mockk
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Malformed proposals written outside the app decode to null instead of a wrong status (#490). */
class ReplacementProposalDecodingTest {
  private val time = Instant.parse("2026-12-03T10:00:00Z")
  private val valid =
      mapOf(
          "productId" to "milk",
          "name" to "Oat milk",
          "unitPriceCents" to 250L,
          "response" to "PENDING",
          "proposedAt" to Timestamp(time.epochSecond, 0),
      )

  private fun decode(data: Map<String, Any?>?): ReplacementProposal? {
    val snapshot = mockk<DocumentSnapshot>()
    every { snapshot.data } returns data?.toMutableMap()
    return snapshot.toReplacementProposal()
  }

  @Test
  fun validProposalsDecode() {
    assertEquals(
        ReplacementProposal("milk", "Oat milk", 250, ReplacementResponse.PENDING, time, null),
        decode(valid),
    )
    val answeredAt = time.plusSeconds(60)
    val declined =
        decode(
            valid +
                ("response" to "DECLINED") +
                ("respondedAt" to Timestamp(answeredAt.epochSecond, 0))
        )
    assertEquals(ReplacementResponse.DECLINED, declined?.response)
    assertEquals(answeredAt, declined?.respondedAt)
    assertEquals(0, decode(valid + ("unitPriceCents" to 0L))?.unitPriceCents)
    assertEquals(
        Int.MAX_VALUE,
        decode(valid + ("unitPriceCents" to Int.MAX_VALUE.toLong()))?.unitPriceCents,
    )
  }

  @Test
  fun malformedProposalsDecodeToNull() {
    val answeredAt = Timestamp(time.epochSecond + 60, 0)
    val answered = valid + ("response" to "ACCEPTED")
    val malformed =
        listOf<Map<String, Any?>?>(null) +
            valid.keys.map { valid - it } +
            listOf(
                valid + ("productId" to 1L),
                valid + ("productId" to " "),
                valid + ("name" to 1L),
                valid + ("name" to " "),
                valid + ("name" to "a".repeat(MAX_REPLACEMENT_NAME_LENGTH + 1)),
                valid + ("unitPriceCents" to "250"),
                valid + ("unitPriceCents" to 2.5),
                valid + ("unitPriceCents" to -1L),
                valid + ("unitPriceCents" to Int.MAX_VALUE + 1L),
                valid + ("response" to "MAYBE"),
                valid + ("response" to "EXPIRED"),
                valid + ("proposedAt" to "2026-12-03"),
                valid + ("respondedAt" to answeredAt),
                answered,
                answered + ("respondedAt" to "now"),
            )
    for (data in malformed) assertNull(data.toString(), decode(data))
  }
}
