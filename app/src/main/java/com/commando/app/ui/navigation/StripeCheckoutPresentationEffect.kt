package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex. Connects Stripe PaymentSheet to the active checkout route. Claude
// Code
// added the presenter seam for the emulator payment journey.
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.commando.app.R
import com.commando.app.ui.orders.CheckoutViewModel
import com.stripe.android.PaymentConfiguration
import com.stripe.android.paymentsheet.PaymentSheet
import com.stripe.android.paymentsheet.PaymentSheetResult

/**
 * Presents the provider for the active checkout. Production always uses Stripe PaymentSheet; the
 * emulator payment journey replaces it, because PaymentSheet needs Stripe's servers.
 */
internal val LocalCheckoutProviderPresenter =
    staticCompositionLocalOf<@Composable (CheckoutViewModel) -> Unit> {
      { model -> StripeCheckoutPresentationEffect(model) }
    }

/** Presents Stripe only for the active checkout and reconciles every result with the server. */
@Composable
internal fun StripeCheckoutPresentationEffect(model: CheckoutViewModel) {
  val context = LocalContext.current
  val merchantName = stringResource(R.string.app_name)
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val paymentSheet =
      PaymentSheet.Builder { result ->
            model.providerReturned(
                failed = result is PaymentSheetResult.Failed,
                completed = result is PaymentSheetResult.Completed,
            )
          }
          .build()
  LaunchedEffect(model, lifecycle, context, merchantName) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      model.providerPresentations.collect { presentation ->
        if (model.canPresentProvider()) {
          PaymentConfiguration.init(context.applicationContext, presentation.publishableKey)
          paymentSheet.presentWithPaymentIntent(
              presentation.clientSecret,
              PaymentSheet.Configuration.Builder(merchantName)
                  .allowsDelayedPaymentMethods(false)
                  .build(),
          )
        }
      }
    }
  }
}
