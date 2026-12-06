package com.commando.app.data.repository.common

// AI assistance: OpenAI Codex.
/** Validates a single Firestore document ID without imposing a domain schema. */
internal fun String.isDocumentId() = isNotBlank() && !contains('/') && this != "." && this != ".."
