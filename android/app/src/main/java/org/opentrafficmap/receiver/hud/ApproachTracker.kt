package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.cits.Geo
import kotlin.math.abs
import kotlin.math.hypot

/** The ingress lane the rider is judged to be on, at the time of the last fix. */
class Approach(
    val model: IntersectionModel,
    val lane: LaneGeo,
    /** Metres to the stop line at [fixMs]; negative once past it. */
    val distM: Double,
    /** Metres right of the lane centre line. */
    val lateralM: Double,
    val headingDiffDeg: Double,
    val fixMs: Long,
    val score: Double,
    /** Rider position in the intersection's local frame. */
    val x: Double,
    val y: Double,
)

class TracePoint(val timeMs: Long, val distM: Double, val speedMps: Double)

class CrossingEvent(val model: IntersectionModel, val lane: LaneGeo, val timeMs: Long, val speedMps: Double)

/**
 * Decides which ingress lane of which intersection the rider is on, keeps that decision stable
 * (hysteresis) and notices when the stop line is crossed.
 */
class ApproachTracker {

    companion object {
        /** How far past the stop line a match is still considered. */
        const val PASS_EXT = 12.0
        private const val HYSTERESIS = 1.5
        private const val LOCKOUT_MS = 30_000L
        private const val TRACE_KEEP_MS = 120_000L
    }

    var current: Approach? = null; private set

    private val trace = ArrayDeque<TracePoint>()
    private var armedKey: Long? = null
    private val lockout = HashMap<Long, Long>()

    fun trace(): List<TracePoint> = trace.toList()

    fun clear() { current = null; trace.clear(); armedKey = null }

    private fun key(model: IntersectionModel, lane: LaneGeo): Long = (model.id.toLong() shl 20) or (lane.id.toLong() and 0xFFFFF)

    private class Cand(
        val model: IntersectionModel, val lane: LaneGeo, val dist: Double, val lateral: Double,
        val hd: Double, val score: Double, val x: Double, val y: Double,
    )

    /**
     * @param speedMps filtered rider speed
     * @param courseDeg direction of travel if known
     * @return a [CrossingEvent] when this fix carried the rider over a stop line
     */
    fun onFix(
        fix: RiderFix, speedMps: Double, courseDeg: Double?, models: List<IntersectionModel>, cfg: HudConfig,
    ): CrossingEvent? {
        val acc = fix.accuracyM.coerceIn(2.0, 30.0)
        val tol = (3.2 + 0.7 * acc).coerceIn(3.5, 12.0)
        val useHeading = courseDeg != null && speedMps > 1.0
        val cands = ArrayList<Cand>()

        for (m in models) {
            val xy = m.toLocal(fix.lat, fix.lon)
            if (hypot(xy[0], xy[1]) > m.radiusM + cfg.lookaheadM) continue
            for (lane in m.ingress) {
                if ((lockout[key(m, lane)] ?: 0L) > fix.timeMs) continue
                val pr = lane.poly.project(xy[0], xy[1], cfg.lookaheadM, PASS_EXT) ?: continue
                val dist = lane.stopS - pr.s
                if (dist > cfg.lookaheadM || dist < -PASS_EXT) continue
                if (abs(pr.lateralRight) > tol) continue
                val hd = if (useHeading) abs(Geo.angleDiff(courseDeg!!, pr.headingDeg)) else 0.0
                if (useHeading && hd > 50.0) continue
                var score = abs(pr.lateralRight) + 0.05 * hd
                if (cfg.preferBikeLanes) {
                    score += when {
                        lane.isBike -> -1.5
                        lane.lane.allowsCyclists -> -0.7
                        else -> 0.0
                    }
                }
                cands += Cand(m, lane, dist, pr.lateralRight, hd, score, xy[0], xy[1])
            }
        }

        val prev = current
        val best = cands.minByOrNull { it.score }
        var chosen: Cand? = best
        if (prev != null && best != null) {
            val same = cands.firstOrNull { it.model.id == prev.model.id && it.lane.id == prev.lane.id }
            if (same != null && best.score + HYSTERESIS > same.score) chosen = same
        }

        var crossing: CrossingEvent? = null
        if (chosen == null) {
            if (prev != null) {
                // lost the lane: if we were at the line, count a pass when the rider is clearly beyond it
                trace.clear()
                armedKey = null
            }
            current = null
            return null
        }

        val k = key(chosen.model, chosen.lane)
        if (prev == null || key(prev.model, prev.lane) != k) { trace.clear(); armedKey = null }
        if (chosen.dist > 3.0) armedKey = k

        val passed = (chosen.dist <= -1.5 && speedMps > 1.0) || chosen.dist <= -10.0
        if (passed && armedKey == k) {
            crossing = CrossingEvent(chosen.model, chosen.lane, fix.timeMs, speedMps)
            armedKey = null
            lockout[k] = fix.timeMs + LOCKOUT_MS
            current = null
            trace.clear()
            if (lockout.size > 64) lockout.entries.removeAll { it.value < fix.timeMs }
            return crossing
        }
        if (passed) {
            // never seen on approach (we started inside the intersection): ignore until we leave
            current = null
            return null
        }

        trace.addLast(TracePoint(fix.timeMs, chosen.dist, speedMps))
        while (trace.isNotEmpty() && trace.first().timeMs < fix.timeMs - TRACE_KEEP_MS) trace.removeFirst()
        current = Approach(chosen.model, chosen.lane, chosen.dist, chosen.lateral, chosen.hd, fix.timeMs, chosen.score, chosen.x, chosen.y)
        return null
    }
}
