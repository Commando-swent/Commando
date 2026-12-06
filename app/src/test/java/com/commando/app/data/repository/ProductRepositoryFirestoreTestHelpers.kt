package com.commando.app.data.repository

import com.commando.app.data.repository.catalogue.ProductResult
import com.commando.app.data.repository.catalogue.normalizeProductSearchText
import com.commando.app.data.repository.common.RepositoryResult

internal fun <T> ProductResult<T>.successData(): T =
    when (this) {
      is RepositoryResult.Success -> data
      is RepositoryResult.Error -> error("Expected success, got $error")
    }

/** Mirrors the importer's searchPrefixes: name and last category segment words, 2 to 15 chars. */
internal fun productSearchPrefixes(name: String, categoryPath: String = ""): Map<String, Boolean> =
    normalizeProductSearchText("$name ${categoryPath.substringAfterLast('>')}")
        .split(Regex("[^a-z0-9]+"))
        .flatMap { word -> (2..minOf(word.length, 15)).map(word::take) }
        .associateWith { true }
