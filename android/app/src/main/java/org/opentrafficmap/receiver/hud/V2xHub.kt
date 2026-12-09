package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.DenmParser
import org.opentrafficmap.receiver.Frame
import org.opentrafficmap.receiver.ItsG5Decoder.MsgType
import org.opentrafficmap.receiver.cits.Geo

/** Message families shown in the rate chart. */
enum class Family(val label: String) { CAM("CAM"), DENM("DENM"), SPAT("SPAT"), MAP("MAP"), OTHER("other") }

class Vehicle(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val headingDeg: Double?,
    val speedMps: Double?,
    val stationType: Int?,
    val seenMs: Long,
)

class Hazard(
    val key: String,
    val cause: DenmParser.Cause?,
    val lat: Double,
    val lon: Double,
    val relevanceM: Int?,
    val seenMs: Long,
    val expiresMs: Long,
)

class HubStats(
    /** Messages per second over the last [seconds] seconds, per family, oldest first. */
    val perSecond: Map<Family, IntArray>,
    val seconds: Int,
    val totalByFamily: Map<Family, Long>,
    val total: Long,
    val stationsSeen: Int,
    val rsusSeen: Int,
    val securedShare: Double,
    val ratePerSec: Double,
)

/**
 * Passive statistics over everything the sniffer hears, plus the road users (CAM) and hazards (DENM)
 * that the HUD can draw.
 */
class V2xHub {

    companion object {
        const val RING = 60
        const val VEHICLE_TTL_MS = 8_000L
        const val STATION_RSU = 15
    }

    private val ring = Array(Family.values().size) { IntArray(RING) }
    private var ringSec = 0L
    private val totals = LongArray(Family.values().size)
    private var total = 0L
    private var securedCount = 0L
    private var securedKnown = 0L

    private val stations = HashMap<Long, Long>()        // id -> last seen ms
    private val rsuStations = HashMap<Long, Long>()
    private val vehicles = HashMap<Long, Vehicle>()
    private val hazards = LinkedHashMap<String, Hazard>()
    private val rsuPos = HashMap<Long, DoubleArray>()

    fun family(t: MsgType): Family = when (t) {
        MsgType.CAM -> Family.CAM
        MsgType.DENM -> Family.DENM
        MsgType.SPATEM -> Family.SPAT
        MsgType.MAPEM -> Family.MAP
        else -> Family.OTHER
    }

    private fun advance(nowMs: Long) {
        val sec = nowMs / 1000
        if (ringSec == 0L) { ringSec = sec; return }
        if (sec <= ringSec) return
        val steps = (sec - ringSec).coerceAtMost(RING.toLong()).toInt()
        for (s in 1..steps) {
            val idx = ((ringSec + s) % RING).toInt()
            for (f in ring) f[idx] = 0
        }
        ringSec = sec
    }

    fun onFrame(f: Frame, nowMs: Long) {
        advance(nowMs)
        val fam = family(f.msgType)
        ring[fam.ordinal][(ringSec % RING).toInt()]++
        totals[fam.ordinal]++
        total++
        f.secured?.let { securedKnown++; if (it) securedCount++ }
        f.stationId?.let { id ->
            stations[id] = nowMs
            if (f.stationType == STATION_RSU) rsuStations[id] = nowMs
        }
        val ll = f.latLon
        when (f.msgType) {
            MsgType.CAM -> if (ll != null && f.stationId != null && f.stationType != STATION_RSU) {
                if (vehicles.size > 400) pruneVehicles(nowMs)
                vehicles[f.stationId] = Vehicle(f.stationId, ll.first, ll.second, f.headingDeg, f.speedMps, f.stationType, nowMs)
            }
            MsgType.SPATEM, MsgType.MAPEM -> if (ll != null && f.stationId != null) rsuPos[f.stationId] = doubleArrayOf(ll.first, ll.second)
            MsgType.DENM -> f.denmEvent?.let { ev -> noteDenm(f, ev, nowMs) }
            else -> {}
        }
    }

    private fun noteDenm(f: Frame, ev: DenmParser.Event, nowMs: Long) {
        val lat = ev.lat ?: f.latLon?.first ?: return
        val lon = ev.lon ?: f.latLon?.second ?: return
        val key = "${f.stationId}:${ev.cause?.causeCode}:${ev.cause?.subCauseCode}:${(lat * 1e5).toLong()}:${(lon * 1e5).toLong()}"
        if (ev.terminated) { hazards.remove(key); return }
        if (hazards.size > 200) pruneHazards(nowMs)
        hazards[key] = Hazard(key, ev.cause, lat, lon, ev.relevanceM, nowMs, nowMs + minOf(ev.validitySeconds, 3600) * 1000L)
    }

    private fun pruneVehicles(nowMs: Long) { vehicles.entries.removeAll { nowMs - it.value.seenMs > VEHICLE_TTL_MS } }
    private fun pruneHazards(nowMs: Long) { hazards.entries.removeAll { it.value.expiresMs < nowMs } }

    fun vehicles(nowMs: Long): List<Vehicle> {
        pruneVehicles(nowMs)
        return vehicles.values.toList()
    }

    fun hazards(nowMs: Long): List<Hazard> {
        pruneHazards(nowMs)
        return hazards.values.toList()
    }

    /** Nearest RSU we have a position for. */
    fun nearestRsu(lat: Double, lon: Double): Pair<Long, Double>? =
        rsuPos.entries.minByOrNull { Geo.distanceM(lat, lon, it.value[0], it.value[1]) }
            ?.let { it.key to Geo.distanceM(lat, lon, it.value[0], it.value[1]) }

    fun stats(nowMs: Long): HubStats {
        advance(nowMs)
        stations.entries.removeAll { nowMs - it.value > 60_000 }
        rsuStations.entries.removeAll { nowMs - it.value > 60_000 }
        val per = HashMap<Family, IntArray>()
        var recent = 0
        for (fam in Family.values()) {
            val out = IntArray(RING)
            for (i in 0 until RING) {
                // oldest first, ending with the current second
                out[i] = ring[fam.ordinal][((ringSec - (RING - 1) + i) % RING + RING).toInt() % RING]
            }
            per[fam] = out
            for (i in RING - 5 until RING) recent += out[i]
        }
        val tot = HashMap<Family, Long>()
        for (fam in Family.values()) tot[fam] = totals[fam.ordinal]
        return HubStats(
            perSecond = per, seconds = RING, totalByFamily = tot, total = total,
            stationsSeen = stations.size, rsusSeen = rsuStations.size,
            securedShare = if (securedKnown == 0L) 0.0 else securedCount.toDouble() / securedKnown,
            ratePerSec = recent / 5.0,
        )
    }
}
