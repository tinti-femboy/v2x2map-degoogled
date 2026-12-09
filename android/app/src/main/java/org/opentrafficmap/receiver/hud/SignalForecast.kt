package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.cits.AdvisorySpeed
import org.opentrafficmap.receiver.cits.IntersectionState
import org.opentrafficmap.receiver.cits.MovementEvent
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.cits.SpatTime
import kotlin.math.max

/**
 * One predicted phase of a signal group. All times are seconds from "now" (negative = in the past).
 * `null` means the infrastructure did not say.
 */
class Phase(
    val state: Int,
    val color: SignalColor,
    val startS: Double?,
    /** Best estimate of the end (likelyTime, else mid-point of min/max, else min). */
    val endS: Double?,
    /** Earliest possible end. */
    val endMinS: Double?,
    /** Latest possible end. */
    val endMaxS: Double?,
    val advisory: AdvisorySpeed?,
) {
    /** True when min and max end differ noticeably (traffic-actuated, uncertain). */
    val uncertain: Boolean get() = endMinS != null && endMaxS != null && endMaxS - endMinS > 1.0
}

/** A stretch of time during which a rider may cross the stop line. */
class Window(
    /** Latest the window could open (conservative); −∞ when already open. */
    val opensS: Double,
    /** Earliest the window could close (conservative); +∞ when no end was announced. */
    val closesS: Double,
    val color: SignalColor,
) {
    val open: Boolean get() = opensS <= 0.0
    val endless: Boolean get() = closesS == Double.POSITIVE_INFINITY
}

class SignalForecast(
    val signalGroup: Int,
    val phases: List<Phase>,
    /** Age of the SPAT message this is based on. */
    val ageS: Double,
    /** `IntersectionStatusObject` of the message (see [IntersectionState.statusFlag]). */
    val status: Int,
    /** Time base: the RSU's own clock (true) or the phone's (false). */
    val rsuClock: Boolean,
) {
    val current: Phase? get() = phases.firstOrNull()
    val color: SignalColor get() = current?.color ?: SignalColor.UNKNOWN

    /** Seconds until the current phase ends (best estimate), never negative. */
    val remainingS: Double? get() = current?.endS?.let { max(it, 0.0) }

    /** Colour at [tS] seconds from now, or null when beyond what was announced. */
    fun colorAt(tS: Double): SignalColor? {
        for (i in phases.indices) {
            val p = phases[i]
            val end = p.endS
            val start = p.startS
            if (i == 0 && tS <= (end ?: Double.POSITIVE_INFINITY)) return p.color
            if (start != null && end != null && tS >= start && tS < end) return p.color
            if (i == phases.lastIndex && end == null && start != null && tS >= start) return p.color
        }
        return null
    }

    /** Gaps in the announced timeline mean we know nothing there; this is the last announced instant. */
    val knownUntilS: Double get() = phases.lastOrNull()?.endS ?: Double.POSITIVE_INFINITY

    /**
     * Passable windows, earliest first. Opening times use the *latest* start and closing times the
     * *earliest* end so that advice stays on the safe side when the infrastructure is unsure.
     */
    fun windows(): List<Window> {
        val out = ArrayList<Window>()
        var i = 0
        while (i < phases.size) {
            val p = phases[i]
            if (!p.color.canPass) { i++; continue }
            val prev = phases.getOrNull(i - 1)
            val opens = if (i == 0) Double.NEGATIVE_INFINITY
                else listOfNotNull(prev?.endMaxS, p.startS).maxOrNull() ?: prev?.endS ?: Double.NEGATIVE_INFINITY
            var j = i
            while (j + 1 < phases.size && phases[j + 1].color.canPass) j++
            val last = phases[j]
            val closes = last.endMinS ?: last.endS ?: Double.POSITIVE_INFINITY
            out += Window(opens, closes, p.color)
            i = j + 1
        }
        return out
    }

    /** Seconds until the next passable window opens (0 if it is open now), or null if none announced. */
    fun nextOpenS(): Double? = windows().firstOrNull { it.closesS > 0.0 }?.let { max(it.opensS, 0.0) }

    /** RSU-provided advisory speed of the current phase, if any. */
    val advisory: AdvisorySpeed? get() = current?.advisory
}

object SignalPredictor {

    /** Marks of 36000 and above are "beyond the hour" / unknown. */
    private const val MARK_LIMIT = 36000

    /**
     * @param rxMs wall-clock time at which [state] was received
     * @param nowMs wall-clock time now
     */
    fun forecast(state: IntersectionState, group: Int, rxMs: Long, nowMs: Long): SignalForecast? {
        val ms = state.states.firstOrNull { it.signalGroup == group } ?: return null
        if (ms.events.isEmpty()) return null
        val rsuTenths = state.hourTenths()
        val ref = rsuTenths?.toDouble() ?: SpatTime.phoneHourTenths(rxMs)
        val ageS = (nowMs - rxMs) / 1000.0

        fun rel(mark: Int?): Double? {
            if (mark == null || mark >= MARK_LIMIT) return null
            return SpatTime.deltaSeconds(mark, ref) - ageS
        }

        val phases = ArrayList<Phase>(ms.events.size)
        var prevEnd: Double? = null
        for ((i, ev) in ms.events.withIndex()) {
            val minE = rel(ev.minEndTime)
            val maxE = rel(ev.maxEndTime)
            val likE = rel(ev.likelyTime)
            var end = likE ?: if (minE != null && maxE != null) (minE + maxE) / 2 else minE ?: maxE
            val start = if (i == 0) null else rel(ev.startTime) ?: prevEnd
            // Later events sometimes carry only a start time: the previous phase then ends there.
            if (i > 0 && start != null) {
                val prev = phases.last()
                if (prev.endS == null) phases[phases.size - 1] = prev.withEnd(start)
            }
            // Keep the timeline monotonic even if the RSU rounds oddly.
            if (end != null && start != null && end < start) end = start
            val minC = if (minE != null && end != null && minE > end) end else minE
            val maxC = if (maxE != null && end != null && maxE < end) end else maxE
            phases += Phase(
                state = ev.state,
                color = SignalColor.fromState(ev.state),
                startS = start,
                endS = end,
                endMinS = minC ?: end,
                endMaxS = maxC ?: end,
                advisory = bestAdvisory(ev),
            )
            prevEnd = end ?: prevEnd
        }
        return SignalForecast(group, phases, ageS, state.status, rsuTenths != null)
    }

    private fun bestAdvisory(ev: MovementEvent): AdvisorySpeed? =
        ev.speeds.firstOrNull { it.speedDmps != null && it.speedDmps in 1..300 && (it.type == 1 || it.type == 2) }
            ?: ev.speeds.firstOrNull { it.speedDmps != null && it.speedDmps in 1..300 }

    private fun Phase.withEnd(end: Double) = Phase(state, color, startS, end, endMinS ?: end, endMaxS ?: end, advisory)
}
