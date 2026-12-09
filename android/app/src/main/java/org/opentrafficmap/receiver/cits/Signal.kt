package org.opentrafficmap.receiver.cits

/** What a lamp shows, derived from ISO TS 19091 `MovementPhaseState`. */
enum class SignalColor(val canPass: Boolean) {
    UNKNOWN(false),
    DARK(false),
    RED(false),
    /** Red + amber: green is about to start (`pre-Movement`). */
    RED_AMBER(false),
    GREEN(true),
    /** Green with a duty to yield (`permissive-Movement-Allowed`). */
    GREEN_PERMISSIVE(true),
    YELLOW(false),
    /** `stop-Then-Proceed`: stop, then go when clear. */
    FLASH_RED(false),
    /** `caution-Conflicting-Traffic`. */
    FLASH_YELLOW(true);

    val isRedFamily: Boolean get() = this == RED || this == RED_AMBER || this == FLASH_RED

    companion object {
        fun fromState(state: Int): SignalColor = when (state) {
            1 -> DARK
            2 -> FLASH_RED
            3 -> RED
            4 -> RED_AMBER
            5 -> GREEN_PERMISSIVE
            6 -> GREEN
            7, 8 -> YELLOW
            9 -> FLASH_YELLOW
            else -> UNKNOWN
        }
    }
}

/**
 * Converts SPAT time marks (tenths of a second since the start of the UTC hour) to
 * "seconds from now". The RSU's own clock (moy + timeStamp in the message) is the
 * reference when present, so a wrong phone clock does not matter.
 */
object SpatTime {
    const val HOUR_TENTHS = 36000.0

    /** Wall clock as tenths of a second since the start of the UTC hour. */
    fun phoneHourTenths(wallMs: Long): Double = ((wallMs % 3_600_000L + 3_600_000L) % 3_600_000L) / 100.0

    /** Signed difference `mark - ref` wrapped into (-1800 s, +1800 s]. */
    fun deltaSeconds(mark: Int, refTenths: Double): Double {
        var d = (mark - refTenths) % HOUR_TENTHS
        if (d > HOUR_TENTHS / 2) d -= HOUR_TENTHS
        if (d <= -HOUR_TENTHS / 2) d += HOUR_TENTHS
        return d / 10.0
    }
}
