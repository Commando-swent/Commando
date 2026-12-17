package com.commando.app.data.repository.catalogue

import com.commando.app.model.FavouriteProducts
import com.commando.app.model.Product
import com.commando.app.model.ProductPage

interface ProductRepository {
  /** Looks up current catalogue records for the product IDs stored on an order. */
  suspend fun getOrderProducts(productIds: List<String>): List<Product> = emptyList()

  /**
   * Returns products for one normalized supermarket chain.
   *
   * The Trip store-name to [storeId] mapping belongs to the catalogue integration layer. Removed
   * products are excluded by the query itself; malformed documents are filtered after the bounded
   * query, so fewer than [limit] products may be returned.
   */
  suspend fun getProducts(storeId: String, limit: Int = 50): ProductResult<List<Product>>

  /**
   * Searches the whole catalogue of one supermarket chain, one bounded page at a time.
   *
   * The [query] is normalized (case, accents, French ligatures) and split into words of at least
   * two characters; a product matches when every word is a prefix of a word in its name or in the
   * last segment of its category path. Only the first five words are used and a blank [query] lists
   * every active product. A [query] longer than 100 characters, or one that is not blank but has no
   * word of at least two characters (such as "a" or "?!"), fails with [ProductError.InvalidQuery]
   * rather than listing everything. Pages are ordered by document ID: pass the returned
   * [ProductPage.nextCursor], with the same [storeId], [query] and [category], for more; it stays
   * valid if that product is removed meanwhile. As with [getProducts], malformed documents are
   * dropped, so a page may hold fewer than [limit] products even when a next page exists.
   */
  suspend fun searchProducts(
      storeId: String,
      query: String,
      cursor: String? = null,
      limit: Int = 50,
      category: String? = null,
  ): ProductResult<ProductPage>

  /**
   * Returns the [Product.category] values of one store's listed products, sorted, as the catalogue
   * importer last wrote them to `stores/{storeId}`: one read, never a catalogue scan. Each value is
   * a valid [searchProducts] category. The list is empty until the store is imported with
   * categories.
   */
  suspend fun getCategories(storeId: String): ProductResult<List<String>>

  /** Returns current products favourited by the authenticated user for one store. */
  suspend fun getFavouriteProducts(storeId: String): ProductResult<FavouriteProducts>

  /** Idempotently adds or removes one store-scoped favourite for the authenticated user. */
  suspend fun setFavourite(
      storeId: String,
      productId: String,
      favourite: Boolean,
  ): ProductResult<Unit>
}
