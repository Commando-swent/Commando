package com.commando.app.data.repository

// AI assistance: Claude Code.
import com.commando.app.model.SubstitutionPreference

/**
 * Substitution data of one order (#490): per-item preferences and the requester's private reference
 * photos. Only the order's requester and the owner of its trip may read them; results of an ended
 * session are discarded with NotAuthenticated. Items are identified by their ordered product ID.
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
}
