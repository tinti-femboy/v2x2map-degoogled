package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.cits.Geo
import org.opentrafficmap.receiver.cits.IntersectionGeometry
import org.opentrafficmap.receiver.cits.IntersectionState

class SpatRecord(val state: IntersectionState, val rxMs: Long, val stationId: Long)

/**
 * Everything the receiver has learned about intersections: static geometry (MAPEM) and the latest
 * signal state (SPATEM), both keyed by the intersection id.
 */
class IntersectionStore(private val maxModels: Int = 128) {

    private class Entry(val model: IntersectionModel, var seenMs: Long)

    private val models = LinkedHashMap<Int, Entry>()
    private val spats = HashMap<Int, SpatRecord>()

    val size: Int get() = models.size

    /** @return true when the geometry is new or changed (worth persisting). */
    fun putMap(g: IntersectionGeometry, nowMs: Long): Boolean {
        if (g.refLat !in -90.0..90.0 || g.refLon !in -180.0..180.0) return false
        if (g.lanes.none { it.nodes.size >= 2 }) return false
        val cur = models[g.id]
        if (cur != null) {
            val cg = cur.model.geometry
            if (cg.revision == g.revision && cg.lanes.size >= g.lanes.size) { cur.seenMs = nowMs; return false }
            if (g.truncated && cg.lanes.size > g.lanes.size) { cur.seenMs = nowMs; return false }
        }
        val model = try { IntersectionModel.build(g) } catch (_: Exception) { return false }
        models[g.id] = Entry(model, nowMs)
        if (models.size > maxModels) {
            val oldest = models.entries.minByOrNull { it.value.seenMs }
            if (oldest != null) { models.remove(oldest.key); spats.remove(oldest.key) }
        }
        return true
    }

    fun putSpat(state: IntersectionState, rxMs: Long, stationId: Long) {
        spats[state.id] = SpatRecord(state, rxMs, stationId)
        models[state.id]?.seenMs = rxMs
        if (spats.size > maxModels * 2) {
            val oldest = spats.entries.minByOrNull { it.value.rxMs }
            if (oldest != null) spats.remove(oldest.key)
        }
    }

    fun model(id: Int): IntersectionModel? = models[id]?.model

    fun spat(id: Int): SpatRecord? = spats[id]

    /** Intersections whose reference point is closer than [rangeM] (plus their own extent). */
    fun near(lat: Double, lon: Double, rangeM: Double): List<IntersectionModel> =
        models.values.map { it.model }.filter {
            Geo.distanceM(lat, lon, it.refLat, it.refLon) <= rangeM + it.radiusM
        }

    fun all(): List<IntersectionModel> = models.values.map { it.model }
}
