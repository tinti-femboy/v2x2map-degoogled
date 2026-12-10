package org.opentrafficmap.receiver.hud

/** Unit the rider wants to see speeds in. Internally everything is metres and seconds. */
enum class SpeedUnit(val label: String, private val perMps: Double) {
    KMH("km/h", 3.6),
    MPH("mph", 2.2369362921),
    MS("m/s", 1.0);

    fun fromMps(v: Double) = v * perMps
    fun toMps(v: Double) = v / perMps

    /** Short distance (metres, or feet for mph). */
    fun distance(m: Double): Double = if (this == MPH) m * 3.28084 else m
    val distanceLabel: String get() = if (this == MPH) "ft" else "m"

    companion object {
        fun parse(s: String?): SpeedUnit = values().firstOrNull { it.name == s } ?: KMH
    }
}

enum class HudTheme { AUTO, DARK, LIGHT, AMOLED, CONTRAST }

/**
 * Everything the HUD can be tuned with. Pure data so the engine can be unit tested on the JVM;
 * [HudPrefs] maps it to SharedPreferences.
 */
data class HudConfig(
    // --- display
    val unit: SpeedUnit = SpeedUnit.KMH,
    /** Top of the speed gauge in [unit]; 0 = auto (nice number above the recent maximum). */
    val gaugeMax: Double = 0.0,
    val theme: HudTheme = HudTheme.AUTO,
    val mirror: Boolean = false,
    val keepScreenOn: Boolean = true,
    val maxBrightness: Boolean = false,
    val sceneHeadingUp: Boolean = true,
    val showScene: Boolean = true,
    val showTimeline: Boolean = true,
    val showCams: Boolean = true,
    /** Show a faint map behind the radar, turned to the heading the app believes (live HUD only). */
    val radarMap: Boolean = true,
    /** How much of the map shows through the radar disc, 0..1. */
    val radarMapAlpha: Double = 0.30,
    val historyMin: Int = 5,
    /** Fill the second between GPS fixes with the phone's accelerometer and gyroscope. */
    val sensorFusion: Boolean = true,

    // --- what counts as an approach
    val lookaheadM: Double = 300.0,
    val preferBikeLanes: Boolean = true,
    val spatMaxAgeS: Double = 6.0,

    // --- speed advice (GLOSA)
    val glosa: Boolean = true,
    val vMinMps: Double = 8.0 / 3.6,
    val vMaxMps: Double = 28.0 / 3.6,
    /** Seconds to keep clear of the *start* of green (reaction / latency). */
    val marginStartS: Double = 1.0,
    /** Seconds to keep clear of the *end* of green. */
    val marginEndS: Double = 2.5,
    val comfortDecel: Double = 1.8,
    val reactionS: Double = 1.0,

    // --- hazards and alerts
    val hazardRadiusM: Double = 500.0,
    val alertHaptics: Boolean = true,
    val alertTones: Boolean = false,
    val alertSpeech: Boolean = false,
)
