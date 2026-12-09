package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.cits.Geo
import org.opentrafficmap.receiver.cits.IntersectionGeometry
import org.opentrafficmap.receiver.cits.LaneConnection
import org.opentrafficmap.receiver.cits.LaneKind
import org.opentrafficmap.receiver.cits.MapLane
import org.opentrafficmap.receiver.cits.Polyline
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

enum class Maneuver(val rank: Int) { STRAIGHT(0), RIGHT(1), LEFT(2), UTURN(3), UNKNOWN(4) }

/** What an ingress lane can do and which signal group governs it. */
class ManeuverLink(
    val maneuver: Maneuver,
    val signalGroup: Int?,
    val toLaneId: Int,
    val connectionId: Int?,
)

/** One lane projected into local metres (x east, y north of the intersection reference point). */
class LaneGeo(
    val lane: MapLane,
    /** Ingress lanes run in the direction of travel (towards the stop line); others in node order. */
    val poly: Polyline,
    val role: Role,
    /** Arclength of the stop line along [poly] (ingress lanes). */
    val stopS: Double,
    val links: List<ManeuverLink>,
) {
    enum class Role { INGRESS, EGRESS, CROSSWALK, OTHER }

    val id: Int get() = lane.id
    val isBike: Boolean get() = lane.kind == LaneKind.BIKE

    /** The link used to colour the lane: straight, else right, left, U-turn. */
    val primaryLink: ManeuverLink? = links
        .filter { it.signalGroup != null }
        .minByOrNull { it.maneuver.rank }

    val primaryGroup: Int? get() = primaryLink?.signalGroup
}

/**
 * A MAPEM intersection prepared for fast geometric queries. Immutable; rebuilt whenever a MAP with a
 * new revision arrives.
 */
class IntersectionModel private constructor(
    val geometry: IntersectionGeometry,
    val lanes: List<LaneGeo>,
    val radiusM: Double,
    val speedLimitMps: Double?,
) {
    val id: Int get() = geometry.id
    val name: String? get() = geometry.name
    val refLat: Double get() = geometry.refLat
    val refLon: Double get() = geometry.refLon

    val ingress: List<LaneGeo> = lanes.filter { it.role == LaneGeo.Role.INGRESS }
    private val byId: Map<Int, LaneGeo> = lanes.associateBy { it.id }

    fun lane(id: Int): LaneGeo? = byId[id]

    /** Local metres of a WGS-84 position. */
    fun toLocal(lat: Double, lon: Double): DoubleArray =
        doubleArrayOf(Geo.east(refLat, refLon, lon), Geo.north(refLat, lat))

    fun fromLocal(x: Double, y: Double): DoubleArray = doubleArrayOf(
        refLat + y / Geo.mPerDegLat(refLat),
        refLon + x / Geo.mPerDegLon(refLat),
    )

    fun speedLimitFor(lane: LaneGeo): Double? {
        lane.lane.speedLimits.firstOrNull { it.type == SPEED_LIMIT_VEHICLE_MAX }?.let { return it.speedUnits * 0.02 }
        return speedLimitMps
    }

    companion object {
        /** `SpeedLimitType.vehicleMaxSpeed` */
        const val SPEED_LIMIT_VEHICLE_MAX = 5

        fun build(g: IntersectionGeometry): IntersectionModel {
            val polys = HashMap<Int, Polyline>()
            val roles = HashMap<Int, LaneGeo.Role>()
            val stops = HashMap<Int, Double>()

            for (l in g.lanes) {
                if (l.nodes.size < 2) continue
                var p = Polyline(
                    DoubleArray(l.nodes.size) { l.nodes[it].xCm / 100.0 },
                    DoubleArray(l.nodes.size) { l.nodes[it].yCm / 100.0 },
                )
                var stopIdx = -1
                for ((i, n) in l.nodes.withIndex()) if (NODE_ATTR_STOP_LINE in n.localAttrs) stopIdx = i
                val role = when {
                    l.kind == LaneKind.CROSSWALK -> LaneGeo.Role.CROSSWALK
                    l.isIngress && !l.isEgress -> LaneGeo.Role.INGRESS
                    l.isEgress && !l.isIngress -> LaneGeo.Role.EGRESS
                    else -> LaneGeo.Role.OTHER
                }
                var stopS = 0.0
                if (role == LaneGeo.Role.INGRESS) {
                    // Convention: node 1 is at the stop line and the list runs away from the junction.
                    // Trust that unless the geometry clearly says otherwise.
                    val dFirst = hypot(p.xs.first(), p.ys.first())
                    val dLast = hypot(p.xs.last(), p.ys.last())
                    val firstIsStop = !(dLast + 5.0 < dFirst)
                    if (firstIsStop) {
                        val n = l.nodes.size
                        p = p.reversed()
                        stopIdx = if (stopIdx >= 0) n - 1 - stopIdx else -1
                    }
                    stopS = if (stopIdx >= 0) p.arcAt(stopIdx) else p.length
                }
                polys[l.id] = p
                roles[l.id] = role
                stops[l.id] = stopS
            }

            val lanes = ArrayList<LaneGeo>()
            for (l in g.lanes) {
                val p = polys[l.id] ?: continue
                val role = roles.getValue(l.id)
                val links = if (role == LaneGeo.Role.INGRESS || role == LaneGeo.Role.CROSSWALK)
                    l.connections.map { c -> link(l, p, c, polys) } else emptyList()
                lanes += LaneGeo(l, p, role, stops.getValue(l.id), links)
            }

            var radius = 0.0
            for (lg in lanes) for (i in 0 until lg.poly.size) radius = max(radius, hypot(lg.poly.xs[i], lg.poly.ys[i]))
            val limit = g.speedLimits.firstOrNull { it.type == SPEED_LIMIT_VEHICLE_MAX }?.let { it.speedUnits * 0.02 }
            return IntersectionModel(g, lanes, radius, limit)
        }

        private fun link(from: MapLane, fromPoly: Polyline, c: LaneConnection, polys: Map<Int, Polyline>): ManeuverLink {
            var m = fromBits(c.maneuvers)
            if (m == Maneuver.UNKNOWN) {
                val to = polys[c.laneId]
                if (to != null && fromPoly.size >= 2) {
                    val dh = Geo.angleDiff(to.startHeading(), fromPoly.endHeading())
                    m = when {
                        abs(dh) <= 35.0 -> Maneuver.STRAIGHT
                        dh in 35.0..145.0 -> Maneuver.RIGHT
                        dh in -145.0..-35.0 -> Maneuver.LEFT
                        else -> Maneuver.UTURN
                    }
                } else m = fromBits(from.maneuvers)
            }
            return ManeuverLink(m, c.signalGroup, c.laneId, c.connectionId)
        }

        /** Exactly one of straight/left/right/U-turn set → that maneuver, else unknown. */
        private fun fromBits(bits: Int?): Maneuver {
            if (bits == null) return Maneuver.UNKNOWN
            fun has(named: Int) = (bits shr (11 - named)) and 1 == 1
            val set = listOfNotNull(
                Maneuver.STRAIGHT.takeIf { has(MapLane.MANEUVER_STRAIGHT) },
                Maneuver.LEFT.takeIf { has(MapLane.MANEUVER_LEFT) },
                Maneuver.RIGHT.takeIf { has(MapLane.MANEUVER_RIGHT) },
                Maneuver.UTURN.takeIf { has(MapLane.MANEUVER_UTURN) },
            )
            return if (set.size == 1) set[0] else Maneuver.UNKNOWN
        }

        /** `NodeAttributeXY.stopLine` */
        const val NODE_ATTR_STOP_LINE = 1
    }
}
