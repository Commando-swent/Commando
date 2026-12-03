package com.commando.app.ui.navigation

// AI assistance: OpenAI Codex. Connects Stripe PaymentSheet to the active checkout route.
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.commando.app.ui.orders.CheckoutViewModel
import com.stripe.android.PaymentConfiguration
import com.stripe.android.paymentsheet.PaymentSheet
import com.stripe.android.paymentsheet.PaymentSheetResult

/** Presents Stripe only for the active checkout and reconciles every result with the server. */
@Composable
internal fun StripeCheckoutPresentationEffect(model: CheckoutViewModel) {
  val context = LocalContext.current
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val paymentSheet =
      PaymentSheet.Builder { result ->
            model.providerReturned(
                failed = result is PaymentSheetResult.Failed,
                completed = result is PaymentSheetResult.Completed,
            )
          }
          .build()
  LaunchedEffect(model, lifecycle, context) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      model.providerPresentations.collect { presentation ->
        if (model.canPresentProvider()) {
          PaymentConfiguration.init(context.applicationContext, presentation.publishableKey)
          paymentSheet.presentWithPaymentIntent(
              presentation.clientSecret,
              PaymentSheet.Configuration.Builder("Command’o")
                  .allowsDelayedPaymentMethods(false)
                  .build(),
          )
        }
      }
    }
  }
}
