package org.opentrafficmap.receiver

import android.content.Context
import android.content.res.Configuration

/** True when the UI is dark: forced in settings, or following a dark system theme. */
fun Context.isNightUi(): Boolean = Prefs.forceDarkMode(this) ||
    (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
