package com.commando.app.ui.orders

// AI assistance: OpenAI Codex. Negotiation typography for the offer and editor.
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.commando.app.ui.theme.Typography

/** Shared type scale for the fee, supporting text and actions. */
internal object OfferTypography {
  private val base = Typography.headlineMedium

  val title = base.copy(fontSize = 28.sp, lineHeight = 35.sp, letterSpacing = (-0.8).sp)
  val amount =
      base.copy(
          fontSize = 52.sp,
          lineHeight = 55.sp,
          letterSpacing = (-1.5).sp,
          fontFeatureSettings = "tnum",
      )
  val currency = base.copy(fontSize = 14.sp, lineHeight = 17.sp, letterSpacing = 0.sp)
  val eyebrow = base.copy(fontSize = 12.sp, lineHeight = 13.sp, letterSpacing = 0.5.sp)
  val badge = base.copy(fontSize = 12.sp, lineHeight = 14.sp, letterSpacing = 0.sp)
  val supporting =
      base.copy(
          fontSize = 14.sp,
          lineHeight = 20.sp,
          fontWeight = FontWeight.Medium,
          letterSpacing = 0.sp,
      )
  val action = base.copy(fontSize = 15.sp, lineHeight = 17.sp, letterSpacing = (-0.2).sp)
}
