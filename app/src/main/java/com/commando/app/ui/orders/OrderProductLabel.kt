package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (#677).
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.commando.app.R

/** Formats a product name for order rows and actions, including its saved package size if known. */
@Composable
internal fun orderProductLabel(name: String, sizeText: String?): String =
    if (sizeText.isNullOrBlank()) name
    else stringResource(R.string.order_product_with_size, name, sizeText)
