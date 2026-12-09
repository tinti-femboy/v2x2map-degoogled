package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.cits.SignalColor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class AdviceKind {
    /** Nothing useful to say (no timing, at the stop line, dark signal ...). */
    NONE,
    /** The current speed already arrives in a green window. */
    HOLD,
    SPEED_UP,
    SLOW_DOWN,
    /** No green is reachable within the comfortable speed range: expect to stand. */
    STOP,
    /** Standing and the light is red: wait. */
    WAIT,
    /** Standing (or crawling) and the light is passable. */
    GO,
    /** Amber and too close to stop comfortably: keep going. */
    CLEAR,
}

/**
 * Result of the green-light optimal speed advisory (GLOSA) computation for one approach.
 * Speeds in m/s, times in seconds from now.
 */
class Advice(
    val kind: AdviceKind,
    /** Recommended average speed band to the stop line (HOLD / SPEED_UP / SLOW_DOWN). */
    val loMps: Double,
    val hiMps: Double,
    /** Arrival time at the current speed, null when (nearly) standing. */
    val etaS: Double?,
    /** Signal colour at that arrival time if the timeline reaches that far. */
    val arrivalColor: SignalColor?,
    /** Seconds inside (+) or outside (−) the nearest passable window edge at the ETA. */
    val marginS: Double?,
    /** Expected standing time at the line when the advice is STOP / WAIT. */
    val waitS: Double?,
    /**
     * Seconds until the next passable window opens (0 = open now). For [AdviceKind.STOP] this is the first
     * window the rider can still reach at full speed, not one that closes before they get there.
     */
    val nextOpenS: Double?,
    val windows: List<Window>,
    /** The window the advice aims for ends with a known time. */
    val confident: Boolean,
    /**
     * HOLD / SPEED_UP / SLOW_DOWN: seconds until the window the speed band aims at opens (0 = it is open now).
     * The signal head on the card shows this, so the lamp and the advice talk about the same green.
     */
    val aimOpensS: Double? = null,
) {
    val hasBand: Boolean get() = kind == AdviceKind.HOLD || kind == AdviceKind.SPEED_UP || kind == AdviceKind.SLOW_DOWN

    companion object {
        val NONE = Advice(AdviceKind.NONE, 0.0, 0.0, null, null, null, null, null, emptyList(), false)
    }
}

object Glosa {

    /** Narrowest speed band (m/s) worth recommending. */
    const val MIN_BAND_MPS = 0.25

    /** Speed error (m/s, ≈1 km/h) tolerated before HOLD turns into SPEED_UP / SLOW_DOWN. */
    const val HOLD_TOL_MPS = 0.3

    fun stoppingDistance(vMps: Double, cfg: HudConfig): Double =
        vMps * cfg.reactionS + vMps * vMps / (2.0 * cfg.comfortDecel)

    fun advise(distM: Double, vMps: Double, fc: SignalForecast?, cfg: HudConfig, limitMps: Double?): Advice {
        if (fc == null || fc.phases.isEmpty()) return Advice.NONE
        val color = fc.color
        if (color == SignalColor.UNKNOWN || color == SignalColor.DARK) return Advice.NONE

        val windows = fc.windows().filter { it.closesS > 0.0 }
        val nextOpen = windows.firstOrNull()?.let { max(it.opensS, 0.0) }
        val standing = vMps < 0.8
        val eta = if (standing) null else distM / vMps
        val arrival = eta?.let { fc.colorAt(it) }
        val margin = eta?.let { marginAt(it, windows) }

        if (distM < 4.0) return Advice(AdviceKind.NONE, 0.0, 0.0, eta, arrival, margin, null, nextOpen, windows, true)

        if (standing) {
            return if (color.canPass)
                Advice(AdviceKind.GO, 0.0, 0.0, null, color, null, null, 0.0, windows, true)
            else
                Advice(AdviceKind.WAIT, 0.0, 0.0, null, color, null, nextOpen, nextOpen, windows, windows.isNotEmpty())
        }

        // Amber too close to stop for: carry on through.
        if (color == SignalColor.YELLOW && distM <= stoppingDistance(vMps, cfg)) {
            return Advice(AdviceKind.CLEAR, vMps, vMps, eta, arrival, margin, null, nextOpen, windows, true)
        }

        val vMax = min(cfg.vMaxMps, limitMps?.takeIf { it > 2.0 } ?: Double.MAX_VALUE)
        val vMin = min(cfg.vMinMps, vMax * 0.5)
        val mS = cfg.marginStartS
        val mE = cfg.marginEndS

        class Band(val lo: Double, val hi: Double, val w: Window)
        val bands = windows.mapNotNull { w ->
            val tMin = max(max(w.opensS + mS, distM / vMax), 0.5)
            val tMax = w.closesS - mE
            if (tMax < tMin) return@mapNotNull null
            val lo = max(vMin, distM / tMax)
            val hi = min(vMax, distM / tMin)
            // a sliver of a band is not advice, it is a coin toss
            if (hi - lo < MIN_BAND_MPS) null else Band(lo, hi, w)
        }

        if (bands.isNotEmpty()) {
            val inside = bands.firstOrNull { vMps >= it.lo - HOLD_TOL_MPS && vMps <= it.hi + HOLD_TOL_MPS }
            val chosen = inside ?: bands.minByOrNull { b ->
                if (vMps < b.lo) b.lo - vMps else vMps - b.hi
            }!!
            val kind = when {
                inside != null -> AdviceKind.HOLD
                vMps < chosen.lo -> AdviceKind.SPEED_UP
                else -> AdviceKind.SLOW_DOWN
            }
            return Advice(kind, chosen.lo, chosen.hi, eta, arrival, margin, null, nextOpen, windows, !chosen.w.endless,
                aimOpensS = max(chosen.w.opensS, 0.0))
        }

        // Nothing reachable: we will have to stand. Aim at the first window that is not already lost even at
        // full speed (the window open right now may be closing before we can get there), and ask how long
        // we would stand if we roll in as slowly as is sensible.
        val fastest = distM / vMax
        val catchable = windows.firstOrNull { it.closesS - mE > fastest }
        var openAt = catchable?.let { max(it.opensS, 0.0) }
        var opensForWait = catchable?.opensS
        if (catchable == null) {
            // The programme announced no further green. When it ends in a red phase, green is the natural
            // successor: good enough for "you will stand about so long", never for a speed band.
            val last = fc.phases.lastOrNull()
            val redEnd = if (last != null && last.color.isRedFamily) (last.endMaxS ?: last.endS) else null
            if (redEnd != null && redEnd > 0.0) { openAt = redEnd; opensForWait = redEnd }
        }
        val wait = opensForWait?.let { max(0.0, it + mS - distM / vMin) }
        return Advice(AdviceKind.STOP, 0.0, 0.0, eta, arrival, margin, wait, openAt, windows, catchable != null)
    }

    /** Seconds inside (+) / outside (−) the nearest window edge at time [t]. */
    fun marginAt(t: Double, windows: List<Window>): Double? {
        if (windows.isEmpty()) return null
        var best = Double.NEGATIVE_INFINITY
        for (w in windows) {
            val inside = t >= w.opensS && t <= w.closesS
            val m = if (inside) min(t - w.opensS, w.closesS - t)
            else -min(abs(t - w.opensS), abs(t - w.closesS))
            if (m > best) best = m
        }
        return if (best.isInfinite()) null else best
    }
}
