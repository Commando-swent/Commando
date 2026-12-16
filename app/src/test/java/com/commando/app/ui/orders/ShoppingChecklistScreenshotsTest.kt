package com.commando.app.ui.orders

// AI assistance: OpenAI Codex (#768).
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.commando.app.model.ReplacementProposal
import com.commando.app.model.ReplacementResponse
import com.commando.app.model.ReplacementStatus
import com.commando.app.model.ShoppingChecklistItem
import com.commando.app.model.ShoppingChecklistLine
import com.commando.app.model.ShoppingChecklistProposal
import com.commando.app.ui.theme.CommandoTheme
import java.io.File
import java.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h917dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShoppingChecklistScreenshotsTest {
  @get:Rule val compose = createComposeRule()

  private fun product(
      store: String,
      name: String,
      price: Int,
      quantity: Int,
      bought: Int = 0,
      size: String? = null,
  ) =
      ShoppingChecklistItem(
          key = "$store:$name",
          storeId = store,
          productId = "$store:$name",
          name = name,
          unitPriceCents = price,
          requiredQuantity = quantity.toLong(),
          purchasedQuantity = bought.toLong(),
          sizeText = size,
          lines =
              buildList {
                if (bought > 0) add(ShoppingChecklistLine("first", bought, true))
                if (quantity > bought) add(ShoppingChecklistLine("second", quantity - bought))
              },
      )

  @Test
  fun multiStore() {
    val pending =
        ShoppingChecklistProposal(
            "second",
            1,
            ReplacementProposal(
                "coop:oat",
                "Soy drink",
                380,
                ReplacementResponse.PENDING,
                Instant.EPOCH,
            ),
            ReplacementStatus.PENDING,
        )
    val items =
        listOf(
            product("migros", "Whole milk", price = 180, quantity = 2, size = "1 L"),
            product("migros", "Penne", price = 200, quantity = 3, bought = 1),
            product("migros", "Sourdough", price = 350, quantity = 1, bought = 1, size = "400 g"),
            product("coop", "Greek yogurt", price = 150, quantity = 2, size = "150 g"),
            product("coop", "Apples", price = 450, quantity = 1, bought = 1, size = "1 kg"),
            product("coop", "Oat drink", price = 380, quantity = 0)
                .copy(proposals = listOf(pending)),
        )
    capture("multi-store", ShoppingChecklistUiState.Content(items, 2460))
  }

  @Test
  @Config(qualifiers = "fr-rFR-w412dp-h917dp-mdpi")
  fun emptyFrench() = capture("empty-fr", ShoppingChecklistUiState.Empty)

  private fun capture(name: String, state: ShoppingChecklistUiState) {
    compose.setContent {
      CommandoTheme { ShoppingChecklistScreen(state, {}, { _, _ -> }, onItemUnavailable = {}) }
    }
    val file = File("build/reports/checklist/$name.png")
    file.parentFile!!.mkdirs()
    val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
    file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
  }
}
