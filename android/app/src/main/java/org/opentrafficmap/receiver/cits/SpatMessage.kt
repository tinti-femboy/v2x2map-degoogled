package org.opentrafficmap.receiver.cits

/** ISO TS 19091 `AdvisorySpeed`: a speed the infrastructure recommends for a movement. */
data class AdvisorySpeed(
    val type: Int,              // 0 none, 1 greenwave, 2 ecoDrive, 3 transit, -1 unknown
    val speedDmps: Int?,        // 0.1 m/s units
    val confidence: Int?,
    val distanceM: Int?,
    val classId: Int?,
) {
    val speedMps: Double? get() = speedDmps?.let { it / 10.0 }
}

/**
 * One predicted phase of a signal group. Time marks are tenths of a second since the
 * start of the current UTC hour (`null` = not provided / 36001 "unknown").
 */
data class MovementEvent(
    val state: Int,             // MovementPhaseState 0..9
    val startTime: Int?,
    val minEndTime: Int?,
    val maxEndTime: Int?,
    val likelyTime: Int?,
    val confidence: Int?,
    val nextTime: Int?,
    val speeds: List<AdvisorySpeed>,
)

data class MovementState(
    val signalGroup: Int,
    val name: String?,
    val events: List<MovementEvent>,
)

data class IntersectionState(
    val name: String?,
    val region: Int?,
    val id: Int,
    val revision: Int,
    /** `IntersectionStatusObject`, bit 0 of the ASN.1 BIT STRING = MSB of this 16-bit value. */
    val status: Int,
    val moy: Int?,              // minute of the year of the RSU clock
    val timeStampMs: Int?,      // ms within that minute
    val enabledLanes: List<Int>,
    val states: List<MovementState>,
) {
    fun statusFlag(namedBit: Int): Boolean = (status shr (15 - namedBit)) and 1 == 1

    /** Tenths of a second since the start of the UTC hour according to the RSU, if it told us. */
    fun hourTenths(): Int? {
        val m = moy ?: return null
        val ms = timeStampMs ?: return null
        if (m > 527040 || ms > 59999) return null
        return (m % 60) * 600 + ms / 100
    }

    companion object {
        const val FLAG_FAILURE_FLASH = 2
        const val FLAG_PREEMPT_ACTIVE = 3
        const val FLAG_PRIORITY_ACTIVE = 4
        const val FLAG_FIXED_TIME = 5
        const val FLAG_TRAFFIC_DEPENDENT = 6
        const val FLAG_FAILURE_MODE = 8
        const val FLAG_OFF = 9
        const val FLAG_NO_VALID_SPAT = 13
    }
}

data class SpatMessage(
    val itsStationId: Long,
    val protocolVersion: Int,
    val timeStampMoy: Int?,
    val name: String?,
    val intersections: List<IntersectionState>,
    val truncated: Boolean = false,
)

/** Decoder for ETSI TS 103 301 SPATEM (`ItsPduHeader` + ISO TS 19091 `SPAT`). */
object SpatemParser {

    const val MESSAGE_ID = 4

    /** @param btpOff offset of the 4-byte BTP header inside [p]. */
    fun parse(p: ByteArray, btpOff: Int): SpatMessage? = parsePdu(p, btpOff + 4)

    /** @param pduOff offset of the `ItsPduHeader` (first byte of the facility message). */
    fun parsePdu(p: ByteArray, pduOff: Int = 0): SpatMessage? {
        val hdr = ItsPdu.header(p, pduOff, MESSAGE_ID) ?: return null
        return try {
            parseSpat(UperReader(p, hdr.bodyOffset), hdr)
        } catch (_: UperException) {
            null
        }
    }

    fun parseSpat(r: UperReader, hdr: ItsPdu.Header): SpatMessage {
        val ext = r.bit()
        val hasTs = r.flag()
        val hasName = r.flag()
        val hasRegional = r.flag()
        val ts = if (hasTs) r.constrainedInt(0, 527040) else null
        val name = if (hasName) r.ia5String(1, 63) else null
        val n = r.constrainedInt(1, 32)
        val list = ArrayList<IntersectionState>(n)
        var truncated = false
        try {
            repeat(n) { list += parseIntersectionState(r) }
            // `regional` and extension additions follow; nothing in them is of interest.
        } catch (e: UperException) {
            if (list.isEmpty()) throw e
            truncated = true
        }
        return SpatMessage(hdr.stationId, hdr.protocolVersion, ts, name, list, truncated)
    }

    private fun parseIntersectionState(r: UperReader): IntersectionState {
        val ext = r.bit()
        val hasName = r.flag()
        val hasMoy = r.flag()
        val hasTs = r.flag()
        val hasEnabled = r.flag()
        val hasManeuver = r.flag()
        val hasRegional = r.flag()

        val name = if (hasName) r.ia5String(1, 63) else null
        val (region, id) = refId(r)
        val revision = r.int(7)
        val status = r.int(16)
        val moy = if (hasMoy) r.constrainedInt(0, 527040) else null
        val ts = if (hasTs) r.int(16) else null
        val enabled = if (hasEnabled) List(r.constrainedInt(1, 16)) { r.int(8) } else emptyList()

        val nStates = r.constrainedInt(1, 255)
        val states = ArrayList<MovementState>(nStates)
        repeat(nStates) { states += parseMovementState(r) }

        if (hasManeuver) skipManeuverAssistList(r)
        if (hasRegional) r.skipRegionalList()
        if (ext == 1) r.skipExtensionAdditions()

        return IntersectionState(name, region, id, revision, status, moy, if (ts == 65535) null else ts, enabled, states)
    }

    /** `IntersectionReferenceID`: optional region (16 bit) + id (16 bit). */
    internal fun refId(r: UperReader): Pair<Int?, Int> {
        val hasRegion = r.flag()
        val region = if (hasRegion) r.int(16) else null
        return region to r.int(16)
    }

    private fun parseMovementState(r: UperReader): MovementState {
        val ext = r.bit()
        val hasName = r.flag()
        val hasManeuver = r.flag()
        val hasRegional = r.flag()
        val name = if (hasName) r.ia5String(1, 63) else null
        val group = r.int(8)
        val nEvents = r.constrainedInt(1, 16)
        val events = ArrayList<MovementEvent>(nEvents)
        repeat(nEvents) { events += parseMovementEvent(r) }
        if (hasManeuver) skipManeuverAssistList(r)
        if (hasRegional) r.skipRegionalList()
        if (ext == 1) r.skipExtensionAdditions()
        return MovementState(group, name, events)
    }

    private fun parseMovementEvent(r: UperReader): MovementEvent {
        val ext = r.bit()
        val hasTiming = r.flag()
        val hasSpeeds = r.flag()
        val hasRegional = r.flag()

        val state = r.constrainedInt(0, 9)          // MovementPhaseState, 10 values, not extensible

        var start: Int? = null; var min: Int? = null; var max: Int? = null
        var likely: Int? = null; var conf: Int? = null; var next: Int? = null
        if (hasTiming) {
            // TimeChangeDetails: not extensible; startTime, maxEndTime, likelyTime, confidence, nextTime optional
            val hasStart = r.flag(); val hasMax = r.flag(); val hasLikely = r.flag()
            val hasConf = r.flag(); val hasNext = r.flag()
            if (hasStart) start = timeMark(r)
            min = timeMark(r)
            if (hasMax) max = timeMark(r)
            if (hasLikely) likely = timeMark(r)
            if (hasConf) conf = r.int(4)
            if (hasNext) next = timeMark(r)
        }
        val speeds = if (hasSpeeds) List(r.constrainedInt(1, 16)) { parseAdvisorySpeed(r) } else emptyList()
        if (hasRegional) r.skipRegionalList()
        if (ext == 1) r.skipExtensionAdditions()
        return MovementEvent(state, start, min, max, likely, conf, next, speeds)
    }

    /** TimeMark (0..36001): 36001 means "unknown". */
    private fun timeMark(r: UperReader): Int? {
        val v = r.constrainedInt(0, 36001)
        return if (v == 36001) null else v
    }

    private fun parseAdvisorySpeed(r: UperReader): AdvisorySpeed {
        val ext = r.bit()
        val hasSpeed = r.flag(); val hasConf = r.flag(); val hasDist = r.flag()
        val hasClass = r.flag(); val hasRegional = r.flag()
        val type = r.enumerated(4, extensible = true)
        val speed = if (hasSpeed) r.constrainedInt(0, 500) else null
        val conf = if (hasConf) r.constrainedInt(0, 7) else null
        val dist = if (hasDist) r.constrainedInt(0, 10000) else null
        val cls = if (hasClass) r.int(8) else null
        if (hasRegional) r.skipRegionalList()
        if (ext == 1) r.skipExtensionAdditions()
        return AdvisorySpeed(type, speed, conf, dist, cls)
    }

    /** `ManeuverAssistList`: only skipped, queue lengths are not used. */
    private fun skipManeuverAssistList(r: UperReader) {
        val n = r.constrainedInt(1, 16)
        repeat(n) {
            val ext = r.bit()
            val hasQueue = r.flag(); val hasStorage = r.flag()
            val hasWait = r.flag(); val hasPed = r.flag(); val hasRegional = r.flag()
            r.skip(8)                                   // connectionID
            if (hasQueue) r.skip(14)                    // ZoneLength 0..10000
            if (hasStorage) r.skip(14)
            if (hasWait) r.skip(1)
            if (hasPed) r.skip(1)
            if (hasRegional) r.skipRegionalList()
            if (ext == 1) r.skipExtensionAdditions()
        }
    }
}

/** Locates and checks the 6-byte `ItsPduHeader` that precedes every ETSI facility message. */
object ItsPdu {
    data class Header(val protocolVersion: Int, val messageId: Int, val stationId: Long, val bodyOffset: Int)

    fun header(p: ByteArray, pduOff: Int, expectedMessageId: Int): Header? {
        val s = pduOff
        if (s < 0 || s + 7 > p.size) return null
        val version = p[s].toInt() and 0xFF
        val id = p[s + 1].toInt() and 0xFF
        if (id != expectedMessageId || version !in 1..2) return null
        var station = 0L
        for (i in 0 until 4) station = (station shl 8) or (p[s + 2 + i].toLong() and 0xFF)
        return Header(version, id, station, s + 6)
    }
}
