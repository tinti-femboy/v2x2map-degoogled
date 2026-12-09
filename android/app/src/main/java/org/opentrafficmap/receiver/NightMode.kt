package org.opentrafficmap.receiver

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.core.view.WindowCompat

/** True when the UI is dark: forced in settings, or following a dark system theme. */
fun Context.isNightUi(): Boolean = Prefs.forceDarkMode(this) ||
    (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

/**
 * Transparent system bars with icons that contrast with whatever is behind them. Left alone, the Material 3 theme paints
 * the status bar in the primary colour and the navigation bar black, so the app looks as if it stops short of the
 * screen edges.
 */
fun Activity.applySystemBars() {
    window.statusBarColor = Color.TRANSPARENT
    window.navigationBarColor = Color.TRANSPARENT
    if (Build.VERSION.SDK_INT >= 29) {
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
    }
    val light = !isNightUi()
    WindowCompat.getInsetsController(window, window.decorView).apply {
        isAppearanceLightStatusBars = light
        isAppearanceLightNavigationBars = light
    }
}
