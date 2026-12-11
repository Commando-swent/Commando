package com.commando.app.data.repository.catalogue

import com.commando.app.data.repository.common.RepositoryResult

sealed class ProductError {
  data object InvalidStore : ProductError()

  data object InvalidLimit : ProductError()

  data object InvalidQuery : ProductError()

  data object InvalidCategory : ProductError()

  data object InvalidCursor : ProductError()

  data object NetworkError : ProductError()

  data object PermissionDenied : ProductError()

  data object InvalidData : ProductError()

  data object Unknown : ProductError()
}

/** Typed product outcome using the shared result implementation. */
typealias ProductResult<T> = RepositoryResult<T, ProductError>
