package org.opentrafficmap.receiver.cits

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

enum class LaneKind { VEHICLE, CROSSWALK, BIKE, SIDEWALK, MEDIAN, STRIPING, TRACKED, PARKING, UNKNOWN }

/** A node of a lane, in centimetres east/north of the intersection reference point. */
data class LaneNode(
    val xCm: Int,
    val yCm: Int,
    /** `NodeAttributeXY` values (1 = stopLine, 6 = downstreamStopLine, ...). */
    val localAttrs: List<Int> = emptyList(),
    val dWidthCm: Int? = null,
)

data class LaneConnection(
    val laneId: Int,
    /** `AllowedManeuvers` (12 bit, bit 0 = MSB). */
    val maneuvers: Int?,
    val remoteRegion: Int?,
    val remoteId: Int?,
    val signalGroup: Int?,
    val userClass: Int?,
    val connectionId: Int?,
)

data class SpeedLimit(val type: Int, val speedUnits: Int) {
    /** `Velocity` is in units of 0.02 m/s. */
    val kmh: Double get() = speedUnits * 0.02 * 3.6
}

data class MapLane(
    val id: Int,
    val name: String?,
    val ingressApproach: Int?,
    val egressApproach: Int?,
    /** `LaneDirection` (2 bit): bit 0 (MSB) ingressPath, bit 1 egressPath. */
    val direction: Int,
    /** `LaneSharing` (10 bit, named bit 0 = MSB). */
    val sharedWith: Int,
    val kind: LaneKind,
    /** Raw `LaneAttributes-*` bit string (8 or 16 bit, named bit 0 = MSB), width in [typeBitsWidth]. */
    val typeBits: Int,
    val typeBitsWidth: Int,
    val maneuvers: Int?,
    val nodes: List<LaneNode>,
    val connections: List<LaneConnection>,
    val overlays: List<Int> = emptyList(),
    val computedFrom: Int? = null,
    val speedLimits: List<SpeedLimit> = emptyList(),
) {
    val isIngress: Boolean get() = direction and 0b10 != 0
    val isEgress: Boolean get() = direction and 0b01 != 0

    fun shares(namedBit: Int): Boolean = (sharedWith shr (9 - namedBit)) and 1 == 1
    fun typeFlag(namedBit: Int): Boolean = (typeBits shr (typeBitsWidth - 1 - namedBit)) and 1 == 1

    /** Cyclists may use this lane: a bike lane, or a lane shared with cyclist traffic. */
    val allowsCyclists: Boolean get() = kind == LaneKind.BIKE || shares(SHARE_CYCLIST) ||
        (kind == LaneKind.CROSSWALK && typeFlag(1))

    val isMaster: Boolean get() = kind == LaneKind.VEHICLE || kind == LaneKind.BIKE

    companion object {
        const val SHARE_INDIVIDUAL_MOTORIZED = 3
        const val SHARE_BUS = 4
        const val SHARE_PEDESTRIANS = 6
        const val SHARE_CYCLIST = 7

        const val MANEUVER_STRAIGHT = 0
        const val MANEUVER_LEFT = 1
        const val MANEUVER_RIGHT = 2
        const val MANEUVER_UTURN = 3
    }

    fun maneuverAllowed(named: Int): Boolean = maneuvers?.let { (it shr (11 - named)) and 1 == 1 } ?: false
}

data class IntersectionGeometry(
    val name: String?,
    val region: Int?,
    val id: Int,
    val revision: Int,
    val refLat: Double,
    val refLon: Double,
    val refElevDm: Int?,
    val laneWidthCm: Int?,
    val speedLimits: List<SpeedLimit>,
    val lanes: List<MapLane>,
    val truncated: Boolean = false,
) {
    fun lane(id: Int): MapLane? = lanes.firstOrNull { it.id == id }
}

data class MapMessage(
    val itsStationId: Long,
    val protocolVersion: Int,
    val timeStampMoy: Int?,
    val revision: Int,
    val intersections: List<IntersectionGeometry>,
)

/** Decoder for ETSI TS 103 301 MAPEM (`ItsPduHeader` + ISO TS 19091 `MapData`). */
object MapemParser {

    const val MESSAGE_ID = 5

    fun parse(p: ByteArray, btpOff: Int): MapMessage? = parsePdu(p, btpOff + 4)

    /** @param pduOff offset of the `ItsPduHeader` (first byte of the facility message). */
    fun parsePdu(p: ByteArray, pduOff: Int = 0): MapMessage? {
        val hdr = ItsPdu.header(p, pduOff, MESSAGE_ID) ?: return null
        return try {
            parseMapData(UperReader(p, hdr.bodyOffset), hdr)
        } catch (_: UperException) {
            null
        }
    }

    fun parseMapData(r: UperReader, hdr: ItsPdu.Header): MapMessage {
        val ext = r.bit()
        val hasTs = r.flag(); val hasLayerType = r.flag(); val hasLayerId = r.flag()
        val hasIntersections = r.flag()
        // roadSegments, dataParameters, restrictionList, regional follow `intersections`
        // and are not needed.
        r.skip(4)

        val ts = if (hasTs) r.constrainedInt(0, 527040) else null
        val revision = r.int(7)
        if (hasLayerType) r.enumerated(8, extensible = true)
        if (hasLayerId) r.constrainedInt(0, 100)

        val list = ArrayList<IntersectionGeometry>()
        if (hasIntersections) {
            val n = r.constrainedInt(1, 32)
            try {
                repeat(n) { list += parseIntersection(r) }
            } catch (e: PartialIntersection) {
                list += e.partial
            }
        }
        return MapMessage(hdr.stationId, hdr.protocolVersion, ts, revision, list)
    }

    /** Raised when lane decoding stopped early; carries the lanes decoded so far. */
    private class PartialIntersection(val partial: IntersectionGeometry, cause: UperException) :
        Exception(cause.message, cause)

    private fun parseIntersection(r: UperReader): IntersectionGeometry {
        val ext = r.bit()
        val hasName = r.flag(); val hasLaneWidth = r.flag(); val hasSpeed = r.flag()
        val hasPreempt = r.flag(); val hasRegional = r.flag()

        val name = if (hasName) r.ia5String(1, 63) else null
        val (region, id) = SpatemParser.refId(r)
        val revision = r.int(7)

        // Position3D
        val pExt = r.bit()
        val hasElev = r.flag(); val pRegional = r.flag()
        val lat = r.constrained(-900000000L, 900000001L)
        val lon = r.constrained(-1800000000L, 1800000001L)
        val elev = if (hasElev) r.constrainedInt(-4096, 61439) else null
        if (pRegional) r.skipRegionalList()
        if (pExt == 1) r.skipExtensionAdditions()
        if (lat !in -900000000L..900000000L || lon !in -1800000000L..1800000000L)
            throw UperException("reference point unavailable")

        val laneWidth = if (hasLaneWidth) r.int(15) else null
        val limits = if (hasSpeed) parseSpeedLimitList(r) else emptyList()

        val refLat = lat / 1e7
        val refLon = lon / 1e7
        val ctx = GeoCtx(refLat, refLon)

        val nLanes = r.constrainedInt(1, 255)
        val lanes = ArrayList<MapLane>(nLanes)
        fun build(truncated: Boolean) = IntersectionGeometry(
            name, region, id, revision, refLat, refLon, elev, laneWidth, limits,
            resolveComputedLanes(lanes, ctx.computed), truncated)

        try {
            repeat(nLanes) { lanes += parseLane(r, ctx) }
            if (hasPreempt) {
                val n = r.constrainedInt(1, 32)
                repeat(n) {                       // SignalControlZone ::= SEQUENCE { zone RegionalExtension, ... }
                    val zExt = r.bit()
                    r.skipRegionalExtension()
                    if (zExt == 1) r.skipExtensionAdditions()
                }
            }
            if (hasRegional) r.skipRegionalList()
            if (ext == 1) r.skipExtensionAdditions()
        } catch (e: UperException) {
            if (lanes.isEmpty()) throw e
            throw PartialIntersection(build(truncated = true), e)
        }
        return build(truncated = false)
    }

    private fun parseSpeedLimitList(r: UperReader): List<SpeedLimit> {
        val n = r.constrainedInt(1, 9)
        return List(n) {
            val type = r.enumerated(13, extensible = true)   // SpeedLimitType
            SpeedLimit(type, r.int(13))                       // Velocity 0..8191
        }
    }

    // ------------------------------------------------------------------ lanes

    /** Equirectangular projection around the intersection reference point. */
    private class GeoCtx(val refLat: Double, val refLon: Double) {
        /** Lanes defined as `ComputedLane`, resolved once all lanes are known. */
        val computed = HashMap<Int, ComputedSpec>()
        val mPerDegLat: Double
        val mPerDegLon: Double
        init {
            val phi = refLat * PI / 180.0
            mPerDegLat = 111132.92 - 559.82 * cos(2 * phi) + 1.175 * cos(4 * phi)
            mPerDegLon = 111412.84 * cos(phi) - 93.5 * cos(3 * phi) + 0.118 * cos(5 * phi)
        }
        fun xCm(lon: Double) = ((lon - refLon) * mPerDegLon * 100.0).roundToInt()
        fun yCm(lat: Double) = ((lat - refLat) * mPerDegLat * 100.0).roundToInt()
    }

    private class ComputedSpec(
        val refLane: Int, val dxCm: Int, val dyCm: Int,
        val rotate: Int?, val scaleX: Int?, val scaleY: Int?,
    )

    private fun parseLane(r: UperReader, ctx: GeoCtx): MapLane {
        val ext = r.bit()
        val hasName = r.flag(); val hasIn = r.flag(); val hasOut = r.flag()
        val hasManeuvers = r.flag(); val hasConnects = r.flag(); val hasOverlays = r.flag()
        val hasRegional = r.flag()

        val id = r.int(8)
        val name = if (hasName) r.ia5String(1, 63) else null
        val inApp = if (hasIn) r.int(4) else null
        val outApp = if (hasOut) r.int(4) else null

        // LaneAttributes: SEQUENCE (not extensible) with one optional (regional)
        val attrRegional = r.flag()
        val direction = r.int(2)
        val shared = r.int(10)
        val (kind, typeBits, typeWidth) = parseLaneType(r)
        if (attrRegional) r.skipRegionalExtension()

        val maneuvers = if (hasManeuvers) r.int(12) else null

        // NodeListXY (CHOICE, extensible): nodes | computed
        val nodes: List<LaneNode>
        var limits: List<SpeedLimit> = emptyList()
        var computedFrom: Int? = null
        if (r.bit() == 1) {                                  // extension alternative
            r.normallySmall(); r.skipOpenType()
            nodes = emptyList()
        } else if (r.bit() == 0) {
            val parsed = parseNodeSet(r, ctx)
            nodes = parsed.first
            limits = parsed.second
        } else {
            val spec = parseComputedLane(r)
            computedFrom = spec.refLane
            nodes = emptyList()
            ctx.computed[id] = spec
        }

        val connections = if (hasConnects) List(r.constrainedInt(1, 16)) { parseConnection(r) } else emptyList()
        val overlays = if (hasOverlays) List(r.constrainedInt(1, 5)) { r.int(8) } else emptyList()
        if (hasRegional) r.skipRegionalList()
        if (ext == 1) r.skipExtensionAdditions()

        return MapLane(id, name, inApp, outApp, direction, shared, kind, typeBits, typeWidth,
            maneuvers, nodes, connections, overlays, computedFrom, limits)
    }

    private fun parseLaneType(r: UperReader): Triple<LaneKind, Int, Int> {
        if (r.bit() == 1) {                                   // extension alternative
            r.normallySmall(); r.skipOpenType()
            return Triple(LaneKind.UNKNOWN, 0, 0)
        }
        return when (val idx = r.constrainedInt(0, 7)) {
            0 -> {                                            // LaneAttributes-Vehicle BIT STRING (SIZE(8,...))
                if (r.bit() == 1) {                           // extended size: length + bits
                    val n = r.lengthDeterminant(); r.skip(n)
                    Triple(LaneKind.VEHICLE, 0, 0)
                } else Triple(LaneKind.VEHICLE, r.int(8), 8)
            }
            else -> {
                val kind = when (idx) {
                    1 -> LaneKind.CROSSWALK
                    2 -> LaneKind.BIKE
                    3 -> LaneKind.SIDEWALK
                    4 -> LaneKind.MEDIAN
                    5 -> LaneKind.STRIPING
                    6 -> LaneKind.TRACKED
                    else -> LaneKind.PARKING
                }
                Triple(kind, r.int(16), 16)
            }
        }
    }

    private fun parseConnection(r: UperReader): LaneConnection {
        // Connection: not extensible; remoteIntersection, signalGroup, userClass, connectionID optional
        val hasRemote = r.flag(); val hasSg = r.flag(); val hasClass = r.flag(); val hasId = r.flag()
        // ConnectingLane: not extensible; maneuver optional
        val hasManeuver = r.flag()
        val lane = r.int(8)
        val maneuver = if (hasManeuver) r.int(12) else null
        var remRegion: Int? = null; var remId: Int? = null
        if (hasRemote) { val (a, b) = SpatemParser.refId(r); remRegion = a; remId = b }
        val sg = if (hasSg) r.int(8) else null
        val cls = if (hasClass) r.int(8) else null
        val cid = if (hasId) r.int(8) else null
        return LaneConnection(lane, maneuver, remRegion, remId, sg, cls, cid)
    }

    private fun parseNodeSet(r: UperReader, ctx: GeoCtx): Pair<List<LaneNode>, List<SpeedLimit>> {
        val n = r.constrainedInt(2, 63)
        val out = ArrayList<LaneNode>(n)
        val limits = ArrayList<SpeedLimit>()
        var x = 0; var y = 0
        repeat(n) {
            val ext = r.bit()
            val hasAttrs = r.flag()
            // NodeOffsetPointXY CHOICE (8 alternatives, not extensible)
            when (r.constrainedInt(0, 7)) {
                0 -> { x += r.constrainedInt(-512, 511); y += r.constrainedInt(-512, 511) }
                1 -> { x += r.constrainedInt(-1024, 1023); y += r.constrainedInt(-1024, 1023) }
                2 -> { x += r.constrainedInt(-2048, 2047); y += r.constrainedInt(-2048, 2047) }
                3 -> { x += r.constrainedInt(-4096, 4095); y += r.constrainedInt(-4096, 4095) }
                4 -> { x += r.constrainedInt(-8192, 8191); y += r.constrainedInt(-8192, 8191) }
                5 -> { x += r.constrainedInt(-32768, 32767); y += r.constrainedInt(-32768, 32767) }
                6 -> {                                       // Node-LLmD-64b: absolute lon/lat
                    val lon = r.constrained(-1800000000L, 1800000001L)
                    val lat = r.constrained(-900000000L, 900000001L)
                    x = ctx.xCm(lon / 1e7); y = ctx.yCm(lat / 1e7)
                }
                else -> throw UperException("regional node offset not supported")
            }
            var attrs: List<Int> = emptyList(); var dw: Int? = null
            if (hasAttrs) {
                val a = parseNodeAttributes(r)
                attrs = a.localNode; dw = a.dWidth
                limits += a.speedLimits
            }
            if (ext == 1) r.skipExtensionAdditions()
            out += LaneNode(x, y, attrs, dw)
        }
        return out to limits
    }

    private class NodeAttrs(val localNode: List<Int>, val dWidth: Int?, val speedLimits: List<SpeedLimit>)

    private fun parseNodeAttributes(r: UperReader): NodeAttrs {
        val ext = r.bit()
        val hasLocal = r.flag(); val hasDisabled = r.flag(); val hasEnabled = r.flag()
        val hasData = r.flag(); val hasDWidth = r.flag(); val hasDElev = r.flag()
        val hasRegional = r.flag()

        val local = if (hasLocal) List(r.constrainedInt(1, 8)) { r.enumerated(12, extensible = true) } else emptyList()
        if (hasDisabled) repeat(r.constrainedInt(1, 8)) { r.enumerated(38, extensible = true) }
        if (hasEnabled) repeat(r.constrainedInt(1, 8)) { r.enumerated(38, extensible = true) }
        val limits = ArrayList<SpeedLimit>()
        if (hasData) {
            repeat(r.constrainedInt(1, 8)) {
                if (r.bit() == 1) { r.normallySmall(); r.skipOpenType() }        // extension alternative
                else when (r.constrainedInt(0, 6)) {
                    0 -> r.skip(9)                  // pathEndPointAngle DeltaAngle (-150..150)
                    1, 2, 3 -> r.skip(8)            // laneCrownPoint* RoadwayCrownAngle (-128..127)
                    4 -> r.skip(9)                  // laneAngle MergeDivergeNodeAngle (-180..180)
                    5 -> limits += parseSpeedLimitList(r)
                    else -> r.skipRegionalList()
                }
            }
        }
        val dWidth = if (hasDWidth) r.constrainedInt(-512, 511) else null
        if (hasDElev) r.skip(10)
        if (hasRegional) r.skipRegionalList()
        if (ext == 1) r.skipExtensionAdditions()
        return NodeAttrs(local, dWidth, limits)
    }

    private fun parseComputedLane(r: UperReader): ComputedSpec {
        val ext = r.bit()
        val hasRotate = r.flag(); val hasSx = r.flag(); val hasSy = r.flag(); val hasRegional = r.flag()
        val ref = r.int(8)
        fun offset(): Int = if (r.bit() == 0) r.constrainedInt(-2047, 2047) else r.constrainedInt(-32767, 32767)
        val dx = offset()
        val dy = offset()
        val rot = if (hasRotate) r.constrainedInt(0, 28800) else null
        val sx = if (hasSx) r.constrainedInt(-2048, 2047) else null
        val sy = if (hasSy) r.constrainedInt(-2048, 2047) else null
        if (hasRegional) r.skipRegionalList()
        if (ext == 1) r.skipExtensionAdditions()
        return ComputedSpec(ref, dx, dy, rot, sx, sy)
    }

    /**
     * Lanes defined as a `ComputedLane` get their nodes from the lane they refer to
     * (shifted, rotated about its first node, scaled).
     */
    private fun resolveComputedLanes(lanes: List<MapLane>, specs: Map<Int, ComputedSpec>): List<MapLane> {
        if (specs.isEmpty()) return lanes
        val byId = lanes.associateBy { it.id }
        val out = lanes.map { l ->
            val spec = specs[l.id]
            val base = spec?.let { byId[it.refLane] }
            if (spec == null || base == null || base.nodes.isEmpty()) l
            else {
                val o = base.nodes[0]
                val ang = (spec.rotate ?: 0) * 0.0125 * PI / 180.0
                val sx = 1.0 + (spec.scaleX ?: 0) * 0.0005
                val sy = 1.0 + (spec.scaleY ?: 0) * 0.0005
                val c = cos(ang); val s = sin(ang)
                val moved = base.nodes.map { n ->
                    val px = (n.xCm - o.xCm) * sx; val py = (n.yCm - o.yCm) * sy
                    LaneNode((o.xCm + px * c - py * s + spec.dxCm).roundToInt(),
                             (o.yCm + px * s + py * c + spec.dyCm).roundToInt(), n.localAttrs, n.dWidthCm)
                }
                l.copy(nodes = moved)
            }
        }
        return out
    }
}
