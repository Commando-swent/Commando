package com.commando.app.data.repository.orders

// AI assistance: Claude Code; confirmed skips (#655).
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.SubstitutionPreference

/**
 * Substitution data of one order (#490): per-item preferences, the requester's private reference
 * photos, the Commando's replacement proposals and the requester's answers. Only the order's
 * requester and the owner of its trip may read them; results of an ended session are discarded with
 * NotAuthenticated. Items are identified by their ordered product ID.
 */
interface SubstitutionRepository {
  /** Saved preferences of [orderId] by product ID; an item without a saved one has no entry. */
  suspend fun getPreferences(orderId: String): OrderResult<Map<String, SubstitutionPreference>>

  /** Requester only, while the order is PENDING: saves [preference] for ordered [productId]. */
  suspend fun setPreference(
      orderId: String,
      productId: String,
      preference: SubstitutionPreference,
  ): OrderResult<Unit>

  /**
   * Requester only, while the order is PENDING: saves or replaces the private reference [photo] of
   * ordered [productId].
   */
  suspend fun saveReferencePhoto(
      orderId: String,
      productId: String,
      photo: ByteArray,
  ): OrderResult<Unit>

  /** Participant read of the reference photo of [productId]; Success(null) when none is stored. */
  suspend fun loadReferencePhoto(orderId: String, productId: String): OrderResult<ByteArray?>

  /**
   * Trip owner only, while the order is ACCEPTED and the item is not "Skip it": stores the
   * replacement [name], [unitPriceCents] (CHF cents) and private [photo] for ordered [productId] in
   * one online transaction, never queued offline. [name] is trimmed before it is checked and
   * stored. One proposal per item; a second one returns PermissionDenied.
   */
  suspend fun proposeReplacement(
      orderId: String,
      productId: String,
      name: String,
      unitPriceCents: Int,
      photo: ByteArray,
  ): OrderResult<Unit>

  /**
   * Trip owner only, while the order is ACCEPTED and its requester chose "Skip it" for [productId]:
   * records that the Commando does not buy the item, so the settlement does not charge it. One
   * online transaction, never queued offline; repeating it after it landed returns Success.
   */
  suspend fun skipItem(orderId: String, productId: String): OrderResult<Unit>

  /**
   * Participant read of the replacement proposals of [orderId] by product ID; an item without a
   * proposal has no entry, and malformed proposals are skipped.
   */
  suspend fun getReplacements(orderId: String): OrderResult<Map<String, ReplacementProposal>>

  /**
   * Participant read of the replacement photo of [productId]; Success(null) when none is stored.
   */
  suspend fun loadReplacementPhoto(orderId: String, productId: String): OrderResult<ByteArray?>

  /**
   * Requester only: accepts ([accept] true) or declines the proposal for [productId] while the
   * order is ACCEPTED and before its answer deadline, and returns the resulting status. The first
   * answer wins: a later call returns the stored answer, and an expired proposal returns EXPIRED;
   * neither writes. The server's clock decides whether an answer is late: a refused late answer
   * returns EXPIRED, or PermissionDenied while this device's clock is behind the server's. Others
   * get PermissionDenied (NotAuthenticated when signed out); a missing proposal NotFound, a
   * malformed one InvalidData. The order itself, its items and totalCents included, never changes:
   * the price difference is settled at checkout.
   */
  suspend fun respondToReplacement(
      orderId: String,
      productId: String,
      accept: Boolean,
  ): OrderResult<ReplacementStatus>
}
