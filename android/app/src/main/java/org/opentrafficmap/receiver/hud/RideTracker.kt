package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.cits.Geo
import org.opentrafficmap.receiver.cits.SignalColor
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/** One GPS fix, independent of the Android `Location` class so the engine runs on the JVM. */
data class RiderFix(
    val lat: Double,
    val lon: Double,
    /** Doppler speed from the receiver; null when the provider has none. */
    val speedMps: Double?,
    /** Course over ground in degrees; null when unknown. */
    val courseDeg: Double?,
    val accuracyM: Double,
    val timeMs: Long,
    val altitudeM: Double? = null,
)

class SpeedSample(val timeMs: Long, val speedMps: Double, val accelMps2: Double, val lat: Double, val lon: Double)

class RideStats(
    val elapsedS: Double,
    val distanceM: Double,
    val movingS: Double,
    val stoppedS: Double,
    val stops: Int,
    val maxMps: Double,
    /** Average over moving time. */
    val avgMovingMps: Double,
    /** Average over elapsed time. */
    val avgMps: Double,
    val crossings: Int,
    val greenCrossings: Int,
    val yellowCrossings: Int,
    val redCrossings: Int,
    /** Seconds spent standing in front of a red signal. */
    val redWaitS: Double,
)

/** One passage over a stop line, for the ledger. */
class Crossing(
    val timeMs: Long,
    val intersection: String?,
    val signalGroup: Int?,
    val color: SignalColor?,
    /** Seconds the phase had left when we crossed (null if unknown). */
    val remainingS: Double?,
    val speedMps: Double,
    /** Seconds we stood in front of this signal. */
    val waitedS: Double,
)

/**
 * Tracks speed, distance, stops and the history for charts. All time arguments are the fix
 * timestamps, so the tracker is deterministic and testable.
 */
class RideTracker(historySec: Int = 300) {

    var historySec: Int = historySec
        set(v) { field = v.coerceIn(30, 3600); trim() }

    private val samples = ArrayDeque<SpeedSample>()
    private val trailPts = ArrayDeque<DoubleArray>()      // t, lat, lon

    var speedMps = 0.0; private set
    var speedValid = false; private set
    var accelMps2 = 0.0; private set
    var courseDeg: Double? = null; private set
    var lastFix: RiderFix? = null; private set
    var lastFixMs = 0L; private set
    var accuracyM = Double.NaN; private set

    private var startMs = 0L
    private var distance = 0.0
    private var moving = 0.0
    private var stopped = 0.0
    private var stops = 0
    private var maxV = 0.0
    private var standingFor = 0.0
    private var inStop = false
    private var redWait = 0.0
    private var curWait = 0.0
    private var green = 0; private var yellow = 0; private var red = 0
    private val ledger = ArrayDeque<Crossing>()
    private var altitudeEma: Double? = null
    private var climb = 0.0
    private var lastAltForClimb: Double? = null

    val crossings: List<Crossing> get() = ledger.toList()

    val series: List<SpeedSample> get() = samples.toList()

    fun trail(): List<DoubleArray> = trailPts.toList()

    fun reset() {
        samples.clear(); trailPts.clear(); ledger.clear()
        speedMps = 0.0; speedValid = false; accelMps2 = 0.0; courseDeg = null; lastFix = null; lastFixMs = 0
        startMs = 0; distance = 0.0; moving = 0.0; stopped = 0.0; stops = 0; maxV = 0.0; standingFor = 0.0
        inStop = false; redWait = 0.0; curWait = 0.0; green = 0; yellow = 0; red = 0
        altitudeEma = null; climb = 0.0; lastAltForClimb = null
    }

    fun onFix(f: RiderFix) {
        val prev = lastFix
        if (prev != null && f.timeMs <= prev.timeMs) return
        val dt = if (prev == null) 0.0 else (f.timeMs - prev.timeMs) / 1000.0
        if (startMs == 0L) startMs = f.timeMs
        val stepM = if (prev != null) Geo.distanceM(prev.lat, prev.lon, f.lat, f.lon) else 0.0

        // raw speed: receiver Doppler speed if offered, else from successive positions
        val raw = when {
            f.speedMps != null && f.speedMps >= 0 -> f.speedMps
            prev != null && dt in 0.3..6.0 -> stepM / dt
            else -> 0.0
        }
        val v = if (f.accuracyM > 80.0) speedMps else raw
        val tau = 0.7
        val newV = if (!speedValid || dt <= 0.0 || dt > 8.0) v else speedMps + (v - speedMps) * (1.0 - exp(-dt / tau))
        val a = if (dt in 0.2..5.0) (newV - speedMps) / dt else 0.0
        accelMps2 = if (samples.isEmpty()) 0.0 else accelMps2 + (a - accelMps2) * 0.5
        speedMps = if (newV < 0.25) 0.0 else newV
        speedValid = true

        // course: receiver value when moving, else direction of travel, else keep
        val c = f.courseDeg
        if (c != null && c >= 0 && raw > 1.0) courseDeg = c
        else if (prev != null && stepM > 4.0 && raw > 1.0) courseDeg = Geo.bearingDeg(prev.lat, prev.lon, f.lat, f.lon)

        if (dt in 0.0..8.0 && prev != null) {
            if (raw > 0.7 && f.accuracyM < 40.0 && stepM < 120.0) distance += stepM
            if (speedMps > 1.0) moving += dt
            if (speedMps < 0.7) stopped += dt
            if (speedMps < 0.6) {
                standingFor += dt
                if (!inStop && standingFor >= 2.0) { inStop = true; stops++ }
            } else { standingFor = 0.0; inStop = false }
        }
        if (speedMps > maxV && f.accuracyM < 40.0) maxV = speedMps

        // barometer-free climb estimate from smoothed GPS altitude; only meaningful as a rough figure
        f.altitudeM?.let { alt ->
            val ema = altitudeEma?.let { it + (alt - it) * 0.15 } ?: alt
            altitudeEma = ema
            val ref = lastAltForClimb
            if (ref == null) lastAltForClimb = ema
            else if (abs(ema - ref) >= 3.0) { if (ema > ref) climb += ema - ref; lastAltForClimb = ema }
        }

        samples.addLast(SpeedSample(f.timeMs, speedMps, accelMps2, f.lat, f.lon))
        val last = trailPts.lastOrNull()
        if (last == null || Geo.distanceM(last[1], last[2], f.lat, f.lon) > 2.0)
            trailPts.addLast(doubleArrayOf(f.timeMs.toDouble(), f.lat, f.lon))
        lastFix = f; lastFixMs = f.timeMs; accuracyM = f.accuracyM
        trim()
    }

    /** Wait bookkeeping fed by the engine while standing in front of a red signal. */
    fun addRedWait(dtS: Double) { redWait += dtS; curWait += dtS }

    fun noteCrossing(c: Crossing) {
        ledger.addLast(c)
        while (ledger.size > 50) ledger.removeFirst()
        when (c.color) {
            SignalColor.GREEN, SignalColor.GREEN_PERMISSIVE, SignalColor.FLASH_YELLOW -> green++
            SignalColor.YELLOW -> yellow++
            SignalColor.RED, SignalColor.RED_AMBER, SignalColor.FLASH_RED -> red++
            else -> {}
        }
        curWait = 0.0
    }

    fun waitedAtCurrentSignal(): Double = curWait
    fun resetCurrentWait() { curWait = 0.0 }

    fun stats(nowMs: Long): RideStats {
        val elapsed = if (startMs == 0L) 0.0 else max(0.0, (nowMs - startMs) / 1000.0)
        return RideStats(
            elapsedS = elapsed, distanceM = distance, movingS = moving, stoppedS = stopped, stops = stops, maxMps = maxV,
            avgMovingMps = if (moving > 1.0) distance / moving else 0.0,
            avgMps = if (elapsed > 1.0) distance / elapsed else 0.0,
            crossings = ledger.size, greenCrossings = green, yellowCrossings = yellow, redCrossings = red,
            redWaitS = redWait,
        )
    }

    val climbM: Double get() = climb

    private fun trim() {
        val lastT = samples.lastOrNull()?.timeMs ?: return
        val cut = lastT - historySec * 1000L
        while (samples.isNotEmpty() && samples.first().timeMs < cut) samples.removeFirst()
        while (trailPts.isNotEmpty() && trailPts.first()[0] < lastT - 90_000L) trailPts.removeFirst()
    }
}
