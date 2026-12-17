package com.commando.app.ui.trips

// AI assistance: Claude Code.
object CreateTripScreenTestTags {
  const val BACK_BUTTON = "createTripBackButton"
  const val STORE_FIELD = "createTripStoreField"
  const val DATE_FIELD = "createTripDateField"
  const val DATE_PICKER = "createTripDatePicker"
  const val TIME_FIELD = "createTripTimeField"
  const val RETURN_TIME_FIELD = "createTripReturnTimeField"
  const val HOUR_WHEEL = "createTripHourWheel"
  const val MINUTE_WHEEL = "createTripMinuteWheel"
  const val PERIOD_WHEEL = "createTripPeriodWheel"
  const val CAPACITY_FIELD = "createTripCapacityField"
  const val CAPACITY_DECREASE = "createTripCapacityDecrease"
  const val CAPACITY_INCREASE = "createTripCapacityIncrease"
  const val HANDOFF_LOCATION_FIELD = "createTripHandoffLocationField"
  const val STORE_ERROR = "createTripStoreError"
  const val DATE_ERROR = "createTripDateError"
  const val TIME_ERROR = "createTripTimeError"
  const val RETURN_TIME_ERROR = "createTripReturnTimeError"
  const val CAPACITY_ERROR = "createTripCapacityError"
  const val HANDOFF_LOCATION_ERROR = "createTripHandoffLocationError"
  const val ERROR_BANNER = "createTripErrorBanner"
  const val UNCERTAIN_BANNER = "createTripUncertainBanner"
  const val OFFLINE_BANNER = "createTripOfflineBanner"
  const val PUBLISH_BUTTON = "createTripPublishButton"
  const val PUBLISH_SUMMARY = "createTripPublishSummary"
  const val PUBLISH_PROGRESS = "createTripPublishProgress"
  const val OVERLAP_PUBLISH_ANYWAY = "createTripOverlapPublishAnyway"
  const val OVERLAP_GO_BACK = "createTripOverlapGoBack"

  fun locationOption(name: String) = "createTripLocationOption_$name"

  /** The quick date chip [daysFromToday] days after today. */
  fun dayOption(daysFromToday: Int) = "createTripDayOption_$daysFromToday"
}
