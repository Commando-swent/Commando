package com.commando.app.data.repository

// AI assistance: Claude Code.
import com.commando.app.model.SubstitutionPreference

/**
 * Substitution data of one order (#490): per-item preferences, the requester's private reference
 * photos and the Commando's replacement proposals. Only the order's requester and the owner of its
 * trip may read them; results of an ended session are discarded with NotAuthenticated. Items are
 * identified by their ordered product ID.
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
   * one write. [name] is trimmed before it is checked and stored. One proposal per item; a second
   * one returns PermissionDenied.
   */
  suspend fun proposeReplacement(
      orderId: String,
      productId: String,
      name: String,
      unitPriceCents: Int,
      photo: ByteArray,
  ): OrderResult<Unit>

  /**
   * Participant read of the replacement photo of [productId]; Success(null) when none is stored.
   */
  suspend fun loadReplacementPhoto(orderId: String, productId: String): OrderResult<ByteArray?>
}
