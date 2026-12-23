package org.robolectric.shadows

/** The insets of the system bars of a phone, which Robolectric leaves out and opens only to its own package. */
fun showSystemBars() =
    SystemUi.systemUiForDefaultDisplay().setBehavior(SystemUi.STANDARD_STATUS_BAR, SystemUi.GESTURAL_NAVIGATION)
