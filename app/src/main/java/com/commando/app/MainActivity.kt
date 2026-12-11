package com.commando.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.core.os.LocaleListCompat
import androidx.core.view.WindowCompat
import com.commando.app.data.cache.FirestoreCachePurger
import com.commando.app.data.repository.orders.DeliveryProgressRepositoryFirestore
import com.commando.app.data.repository.orders.HandoffDetailsRepositoryFirestore
import com.commando.app.data.repository.orders.OrderNegotiationRepositoryFirestore
import com.commando.app.data.repository.orders.OrderProblemRepositoryFirestore
import com.commando.app.data.repository.orders.ReceiptRepositoryFirestore
import com.commando.app.data.repository.orders.SubstitutionRepositoryFirestore
import com.commando.app.data.repository.payments.StripeCheckoutPaymentRepository
import com.commando.app.data.repository.profile.ProfilePhotoRepositoryFirestore
import com.commando.app.model.authentication.AuthRepositoryProvider
import com.commando.app.resources.C
import com.commando.app.ui.navigation.CommandoApp
import com.commando.app.ui.orders.OrderNegotiationIntegration
import com.commando.app.ui.theme.CommandoTheme

/** Hosts Compose and Android's persisted, installation-wide language preference. */
class MainActivity : AppCompatActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // AI assistance: OpenAI Codex. Compose draws behind transparent system bars. Claude Code wired
    // the sign-out cache purge (#464).
    WindowCompat.enableEdgeToEdge(window)
    setContent {
      CommandoTheme {
        // A surface container using the 'background' color from the theme
        Surface(
            modifier = Modifier.fillMaxSize().semantics { testTag = C.Tag.main_screen_container },
            color = MaterialTheme.colorScheme.background,
        ) {
          val auth = remember { AuthRepositoryProvider.repository }
          // Purges Firestore's disk cache on sign-out when no account may have queued writes
          // (#549).
          // Shared by the process, so a recreated activity sees the same sign-out.
          val purger = remember { FirestoreCachePurger.shared(applicationContext) }
          val photos = remember { ProfilePhotoRepositoryFirestore(contentResolver, auth) }
          CommandoApp(
              repository = auth,
              photoRepository = photos,
              problemFactory = { identity -> OrderProblemRepositoryFirestore(identity) },
              deliveryFactory = { identity -> DeliveryProgressRepositoryFirestore(identity) },
              receiptFactory = { identity -> ReceiptRepositoryFirestore(identity) },
              handoffFactory = { identity -> HandoffDetailsRepositoryFirestore(identity) },
              replacementFactory = { identity -> SubstitutionRepositoryFirestore(identity) },
              paymentRepositoryFactory = { identity -> StripeCheckoutPaymentRepository(identity) },
              cachePurger = purger,
              negotiation =
                  OrderNegotiationIntegration { identity ->
                    OrderNegotiationRepositoryFirestore(identity)
                  },
              onLanguageSelected = { language ->
                AppCompatDelegate.setApplicationLocales(
                    LocaleListCompat.forLanguageTags(language.tag)
                )
              },
          )
        }
      }
    }
  }
}
