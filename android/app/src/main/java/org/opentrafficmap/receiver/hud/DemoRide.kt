package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.DenmParser
import org.opentrafficmap.receiver.Frame
import org.opentrafficmap.receiver.ItsG5Decoder.MsgType
import org.opentrafficmap.receiver.cits.Geo
import org.opentrafficmap.receiver.cits.MapMessage
import org.opentrafficmap.receiver.cits.MapemParser
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.cits.SpatMessage
import org.opentrafficmap.receiver.cits.SpatemParser
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Generated MAPEM + one 90 s signal cycle of SPATEMs (see tools/cits-vectors/gen_vectors.py). */
class DemoAssets(val mapPdu: ByteArray, val spatPdus: List<ByteArray>) {
    companion object {
        /** `[u16 big-endian length][pdu]` repeated. */
        fun splitSpatBlob(blob: ByteArray): List<ByteArray> {
            val out = ArrayList<ByteArray>()
            var i = 0
            while (i + 2 <= blob.size) {
                val n = ((blob[i].toInt() and 0xFF) shl 8) or (blob[i + 1].toInt() and 0xFF)
                i += 2
                if (n == 0 || i + n > blob.size) break
                out += blob.copyOfRange(i, i + n)
                i += n
            }
            return out
        }
    }
}

/**
 * A virtual rider on a virtual four-arm junction, driven by real SPATEM/MAPEM messages. It exercises
 * the whole HUD pipeline without any hardware, and doubles as the deterministic scenario for tests.
 *
 * Every other lap the rider follows the speed advice; in between it cruises and brakes for red like
 * most people do, so both the "advice kept" and "advice ignored" displays occur.
 */
class DemoRide(
    private val engine: HudEngine,
    assets: DemoAssets,
    private val startMs: Long,
    private val mode: Mode = Mode.MIXED,
    /** Shifts the position in the 90 s signal cycle the ride starts at. */
    private val cycleOffsetS: Int = 0,
) {

    /** How the virtual rider treats the speed advice. */
    enum class Mode { MIXED, FOLLOW, NAIVE }

    companion object {
        const val REF_LAT = 51.0
        const val REF_LON = 10.0
        const val CYCLE_S = 90
        const val START_D = 230.0
        const val END_D = -110.0
        const val LANE_OFFSET = 7.9
        const val BIKE_STOP_D = 7.0
        private const val RSU_ID = 9001L
        private const val RSU_TYPE = 15
        private val FWD = arrayOf(doubleArrayOf(0.0, 1.0), doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, -1.0), doubleArrayOf(-1.0, 0.0))
        private val HEADING = doubleArrayOf(0.0, 90.0, 180.0, 270.0)
    }

    private val spat: List<SpatMessage?> = assets.spatPdus.map { SpatemParser.parsePdu(it, 0) }
    private val map: MapMessage? = MapemParser.parsePdu(assets.mapPdu, 0)
    private val mapPdu = assets.mapPdu

    var arm = 0; private set
    var lap = 0; private set
    var distFromCentre = START_D; private set
    var speedMps = 5.0; private set
    var followAdvice = mode == Mode.FOLLOW; private set

    private var lastIdx = -1
    private var lastMapMs = startMs - 10_000L
    private var lastFixMs = startMs - 10_000L
    private var lastTickMs = startMs
    private var seed = 12345L

    private fun noise(): Double {
        seed = (seed * 6364136223846793005L + 1442695040888963407L)
        return ((seed ushr 33) % 2001) / 1000.0 - 1.0          // −1..1
    }

    /** Local position (x east, y north) of the rider. */
    fun position(): DoubleArray {
        val f = FWD[arm]
        val rx = f[1]; val ry = -f[0]
        return doubleArrayOf(-distFromCentre * f[0] + LANE_OFFSET * rx, -distFromCentre * f[1] + LANE_OFFSET * ry)
    }

    fun tick(nowMs: Long) {
        // 1. what the roadside unit broadcasts (as frames, so the message statistics fill up like on the road)
        if (spat.isNotEmpty()) {
            val idx = ((((nowMs - startMs) / 1000).toInt() + cycleOffsetS) % CYCLE_S).coerceIn(0, spat.size - 1)
            if (idx != lastIdx) {
                lastIdx = idx
                spat[idx]?.let { engine.onFrame(frame(nowMs, MsgType.SPATEM, RSU_ID, RSU_TYPE, REF_LAT, REF_LON, spat = it), nowMs) }
            }
        }
        if (nowMs - lastMapMs >= 3000) {
            lastMapMs = nowMs
            map?.let { engine.onFrame(frame(nowMs, MsgType.MAPEM, RSU_ID, RSU_TYPE, REF_LAT, REF_LON, mapMsg = it, mapPdu = mapPdu), nowMs) }
        }
        broadcastTraffic(nowMs)

        // 2. the rider
        val dt = ((nowMs - lastTickMs) / 1000.0).coerceIn(0.0, 0.5)
        lastTickMs = nowMs
        if (dt > 0.0) {
            speedMps = max(0.0, speedMps + acceleration(nowMs) * dt)
            if (speedMps < 0.05) speedMps = 0.0
            distFromCentre -= speedMps * dt
            if (distFromCentre < END_D) {
                arm = (arm + 1) % 4
                if (arm == 0) lap++
                followAdvice = when (mode) { Mode.FOLLOW -> true; Mode.NAIVE -> false; Mode.MIXED -> (lap + arm) % 2 == 1 }
                distFromCentre = START_D
                speedMps = max(speedMps, 4.5)
            }
        }

        // 3. a GPS fix once per second, with the usual small errors
        if (nowMs - lastFixMs >= 1000) {
            lastFixMs = nowMs
            val p = position()
            val x = p[0] + noise() * 0.9
            val y = p[1] + noise() * 0.9
            val lat = REF_LAT + y / Geo.mPerDegLat(REF_LAT)
            val lon = REF_LON + x / Geo.mPerDegLon(REF_LAT)
            engine.onFix(RiderFix(lat, lon, max(0.0, speedMps + noise() * 0.08), HEADING[arm], 3.0 + abs(noise()) * 2.0, nowMs))
        }
    }

    // ---- other road users and a hazard, so radar, scene and alerts have something to show

    private var seq = 0L
    private var lastCamMs = startMs - 10_000L
    private var lastDenmMs = startMs - 10_000L

    private fun frame(
        nowMs: Long, type: MsgType, station: Long, stationType: Int?, lat: Double?, lon: Double?,
        heading: Double? = null, speed: Double? = null, secured: Boolean = true,
        spat: SpatMessage? = null, mapMsg: MapMessage? = null, mapPdu: ByteArray? = null, denm: DenmParser.Event? = null,
    ) = Frame(seq++, nowMs / 1000, (nowMs % 1000) * 1000, ByteArray(0), null, type, station, stationType,
        if (lat != null && lon != null) lat to lon else null, heading, speed,
        secured = secured, denmCause = denm?.cause, denmEvent = denm, spat = spat, mapMsg = mapMsg, mapPdu = mapPdu)

    /** Local metres (x east, y north) of a point [along] the rider's direction of travel and [lateral] to its right. */
    private fun world(along: Double, lateral: Double): DoubleArray {
        val f = FWD[arm]
        return doubleArrayOf(along * f[0] + lateral * f[1], along * f[1] - lateral * f[0])
    }

    private fun broadcastTraffic(nowMs: Long) {
        val t = (nowMs - startMs) / 1000.0
        fun wrap(v: Double, lo: Double, hi: Double): Double { val span = hi - lo; return ((v - lo) % span + span) % span + lo }
        class Road(val id: Long, val type: Int, val along: Double, val lateral: Double, val headingDelta: Double, val speed: Double, val secured: Boolean)
        val users = listOf(
            Road(7001, 5, -4.0, wrap(-120.0 + t * 8.0, -120.0, 120.0), 90.0, 8.0, true),                                                    // car crossing from the left
            Road(7002, 5, wrap(160.0 - t * 8.5, -160.0, 160.0), -4.2, 180.0, 8.5, true),                                                     // oncoming car
            Road(7003, 2, wrap(-200.0 + t * 5.0, -200.0, 200.0), LANE_OFFSET, 0.0, 5.0, true),                                              // cyclist in the rider's lane
            Road(7004, 1, 10.0, wrap(-14.0 + t * 1.4, -14.0, 14.0), 90.0, 1.4, false),                                                      // pedestrian on the crosswalk
            Road(7005, 8, 4.0, wrap(100.0 - t * 6.0, -100.0, 100.0), 270.0, 6.0, true),                                                     // lorry crossing from the right
        )
        if (nowMs - lastCamMs >= 500) {
            lastCamMs = nowMs
            for (u in users) {
                val p = world(u.along, u.lateral)
                val lat = REF_LAT + p[1] / Geo.mPerDegLat(REF_LAT)
                val lon = REF_LON + p[0] / Geo.mPerDegLon(REF_LAT)
                engine.onFrame(frame(nowMs, MsgType.CAM, u.id, u.type, lat, lon, (HEADING[arm] + u.headingDelta) % 360.0, u.speed, u.secured), nowMs)
            }
        }
        if (nowMs - lastDenmMs >= 2000) {
            lastDenmMs = nowMs
            // road works on the northern exit lane: fixed in the world, whichever arm the rider uses
            val lat = REF_LAT + 46.0 / Geo.mPerDegLat(REF_LAT)
            val lon = REF_LON + LANE_OFFSET / Geo.mPerDegLon(REF_LAT)
            val ev = DenmParser.Event(DenmParser.Cause(3, 0), lat, lon, 500, 30, false)
            engine.onFrame(frame(nowMs, MsgType.DENM, RSU_ID + 1, RSU_TYPE, lat, lon, denm = ev), nowMs)
        }
    }

    /** Longitudinal acceleration the rider applies right now (m/s²). */
    private fun acceleration(nowMs: Long): Double {
        val cruise = 22.0 / 3.6
        val snap = engine.snapshot(nowMs)
        val a = snap.approach
        var target = cruise
        var stopAtLine = false
        var gap = 0.0
        if (a != null) {
            val adv = a.advice
            val dist = a.distM
            val color = a.primary?.forecast?.color
            if (followAdvice && adv.hasBand) target = ((adv.loMps + adv.hiMps) / 2).coerceIn(2.0, 8.0)
            val red = color != null && !color.canPass && color != SignalColor.YELLOW && color != SignalColor.UNKNOWN
            val canStopOnAmber = color == SignalColor.YELLOW && dist > Glosa.stoppingDistance(speedMps, snap.config) + 1.0
            if ((red || canStopOnAmber) && dist > -1.0) {
                stopAtLine = true
                gap = max(dist - 1.2, 0.2)
            }
        }
        var acc = ((target - speedMps) / 0.8).coerceIn(-2.2, 1.0)
        if (stopAtLine) {
            if (speedMps < 1.0 && gap < 3.0) return -speedMps / 0.1         // standing in front of the line
            val need = speedMps * speedMps / (2.0 * gap)                  // constant deceleration that stops at the line
            acc = if (need > 0.2) max(min(acc, -need * 1.08), -4.0) else min(acc, 0.0)
        }
        return acc
    }
}
