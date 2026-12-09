package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.Frame
import org.opentrafficmap.receiver.cits.Geo
import org.opentrafficmap.receiver.cits.MapMessage
import org.opentrafficmap.receiver.cits.MapemParser
import org.opentrafficmap.receiver.cits.SignalColor
import org.opentrafficmap.receiver.cits.SpatMessage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private const val MAX_EVENTS = 32

/**
 * The brain of the cycling HUD. Feed it GPS fixes and received V2X frames; ask it for a [HudSnapshot]
 * whenever the screen wants to redraw. Everything is pure Kotlin (no Android types) so it can be
 * unit tested and driven by the demo ride.
 *
 * All timestamps are wall-clock milliseconds on one common clock (use `System.currentTimeMillis()`
 * when the event is received); SPAT time marks are converted with the RSU's own clock when it sent one.
 */
class HudEngine(config: HudConfig = HudConfig()) {

    @Volatile
    var config: HudConfig = config
        set(v) { field = v; ride.historySec = v.historyMin * 60; motion.enabled = v.sensorFusion }

    val store = IntersectionStore()
    val ride = RideTracker(config.historyMin * 60)
    val hub = V2xHub()

    /** GPS fixes are 1 Hz; this fills the gaps from the phone's motion sensors (see [DeadReckoner]). */
    val motion = DeadReckoner().also { it.enabled = config.sensorFusion }
    private val approach = ApproachTracker()

    /** Invoked with (intersection id, MAPEM facility bytes) when new geometry should be cached. */
    @Volatile var mapSink: ((Int, ByteArray) -> Unit)? = null

    private val events = ArrayDeque<HudEvent>()

    /** Queues a cue; when nobody drains the queue (HUD closed, demo showing) the oldest cues fall off. */
    private fun post(e: HudEvent) {
        events.addLast(e)
        while (events.size > MAX_EVENTS) events.removeFirst()
    }

    // edge detection for cues
    private var evColor: SignalColor? = null
    private var evApproachKey = 0L
    private var evAdvice = AdviceKind.NONE
    private var evAdviceSince = 0L
    private var evAdviceCued = true
    private var evLastCue = 0L
    private var evLastCueKind = AdviceKind.NONE
    private val knownHazards = HashSet<String>()

    @Synchronized
    fun reset() {
        ride.reset(); approach.clear(); events.clear(); knownHazards.clear(); motion.reset()
        evColor = null; evAdvice = AdviceKind.NONE
    }

    // ------------------------------------------------------------------ inputs

    @Synchronized
    fun onFrame(f: Frame, nowMs: Long) {
        hub.onFrame(f, nowMs)
        f.spat?.let { onSpatMessage(it, nowMs) }
        f.mapMsg?.let { onMapMessage(it, nowMs, f.mapPdu) }
    }

    @Synchronized
    fun onSpatMessage(msg: SpatMessage, rxMs: Long) {
        for (st in msg.intersections) store.putSpat(st, rxMs, msg.itsStationId)
    }

    @Synchronized
    fun onMapMessage(msg: MapMessage, rxMs: Long, pdu: ByteArray?) {
        for (g in msg.intersections) {
            if (store.putMap(g, rxMs) && pdu != null) mapSink?.invoke(g.id, pdu)
        }
    }

    /** Restore geometry that was cached by an earlier run. */
    @Synchronized
    fun loadCachedMap(pdu: ByteArray, nowMs: Long) {
        val msg = MapemParser.parsePdu(pdu, 0) ?: return
        for (g in msg.intersections) store.putMap(g, nowMs)
    }

    /** Horizontal acceleration in the world frame (east, north, m/s²) and yaw rate about the vertical (rad/s, CCW +). */
    fun onMotionSample(tMs: Long, aEast: Double, aNorth: Double, yawRateUp: Double) = motion.onSample(tMs, aEast, aNorth, yawRateUp)

    @Synchronized
    fun onFix(fix: RiderFix) {
        val cfg = config
        val prevMs = ride.lastFixMs
        ride.onFix(fix)
        if (ride.lastFixMs != fix.timeMs) return   // rejected as out-of-order
        // Doppler speed is the better anchor; the tracker's smoothed one is only the fallback
        val anchorSpeed = if (fix.speedMps != null && fix.speedMps >= 0 && fix.accuracyM <= 80.0) fix.speedMps else ride.speedMps
        motion.onFix(fix.timeMs, fix.lat, fix.lon, anchorSpeed, ride.courseDeg)

        val models = store.near(fix.lat, fix.lon, cfg.lookaheadM + 150.0)
        val before = approach.current
        val crossing = approach.onFix(fix, ride.speedMps, ride.courseDeg, models, cfg)

        val cur = approach.current
        val dt = if (prevMs == 0L) 0.0 else min((fix.timeMs - prevMs) / 1000.0, 5.0)
        if (before != null && (cur == null || cur.lane.id != before.lane.id || cur.model.id != before.model.id) && crossing == null) {
            ride.resetCurrentWait()
        }
        if (cur != null && cur.distM < 40.0 && ride.speedMps < 0.8) {
            val fc = primaryForecast(cur, fix.timeMs)
            if (fc != null && fc.color.isRedFamily) ride.addRedWait(dt)
        }
        if (crossing != null) registerCrossing(crossing, fix)
    }

    private fun registerCrossing(c: CrossingEvent, fix: RiderFix) {
        val group = c.lane.primaryGroup
        val rec = store.spat(c.model.id)
        val fc = if (group != null && rec != null && (fix.timeMs - rec.rxMs) / 1000.0 <= config.spatMaxAgeS * 2)
            SignalPredictor.forecast(rec.state, group, rec.rxMs, fix.timeMs) else null
        val color = fc?.color?.takeIf { it != SignalColor.UNKNOWN }
        ride.noteCrossing(
            Crossing(
                timeMs = fix.timeMs, intersection = c.model.name, signalGroup = group, color = color,
                remainingS = fc?.remainingS, speedMps = c.speedMps, waitedS = ride.waitedAtCurrentSignal(),
            )
        )
        post(HudEvent.Crossed(color))
    }

    private fun primaryForecast(a: Approach, nowMs: Long): SignalForecast? {
        val group = a.lane.primaryGroup ?: inheritedLinks(a.model, a.lane).firstOrNull()?.signalGroup ?: return null
        val rec = store.spat(a.model.id) ?: return null
        return SignalPredictor.forecast(rec.state, group, rec.rxMs, nowMs)
    }

    /** Manoeuvre links to show for [lane]; falls back to a sibling lane of the same approach. */
    private fun inheritedLinks(model: IntersectionModel, lane: LaneGeo): List<ManeuverLink> {
        val own = lane.links.filter { it.signalGroup != null }
        if (own.isNotEmpty()) return own
        val sib = model.ingress.filter {
            it.id != lane.id && it.lane.ingressApproach == lane.lane.ingressApproach && it.links.any { l -> l.signalGroup != null }
        }.sortedBy { if (it.isBike == lane.isBike) 0 else 1 }
        return sib.firstOrNull()?.links?.filter { it.signalGroup != null } ?: emptyList()
    }

    // ------------------------------------------------------------------ output

    @Synchronized
    fun drainEvents(): List<HudEvent> {
        if (events.isEmpty()) return emptyList()
        val out = events.toList()
        events.clear()
        return out
    }

    @Synchronized
    fun snapshot(nowMs: Long): HudSnapshot {
        val cfg = config
        val fix = ride.lastFix
        val fixAgeS = if (fix == null) Double.POSITIVE_INFINITY else max(0.0, (nowMs - ride.lastFixMs) / 1000.0)
        val hasFix = fix != null && fixAgeS < 6.0
        // between two fixes the motion sensors carry speed, heading and position; without them (or when they
        // disagree with GPS) this is the plain GPS path with constant-velocity extrapolation, as before
        val est = if (hasFix && cfg.sensorFusion) motion.estimate(nowMs)?.takeIf { it.fused } else null
        val speed = est?.speedMps ?: if (hasFix) ride.speedMps else 0.0
        val course = est?.courseDeg ?: ride.courseDeg
        val dtFix = min(fixAgeS, 3.0)
        val travelled = est?.travelledM ?: (speed * dtFix)
        val lat = est?.lat ?: fix?.lat
        val lon = est?.lon ?: fix?.lon

        // --- approach
        val ap = if (hasFix) approach.current else null
        var approachView: ApproachView? = null
        var sceneModel: IntersectionModel? = null
        var riderX = 0.0
        var riderY = 0.0
        if (ap != null) {
            val rec = store.spat(ap.model.id)
            val ageS = rec?.let { (nowMs - it.rxMs) / 1000.0 }
            val fresh = ageS != null && ageS <= cfg.spatMaxAgeS
            val distNow = max(ap.distM - travelled, -ApproachTracker.PASS_EXT)
            val own = ap.lane.links.any { it.signalGroup != null }
            val usable = inheritedLinks(ap.model, ap.lane)
            val byGroup = LinkedHashMap<Int, MutableList<Maneuver>>()
            for (l in usable.sortedBy { it.maneuver.rank }) byGroup.getOrPut(l.signalGroup!!) { ArrayList() }.add(l.maneuver)
            val links = byGroup.map { (g, ms) ->
                LinkView(g, ms.distinct(), if (rec != null) SignalPredictor.forecast(rec.state, g, rec.rxMs, nowMs) else null)
            }
            val primaryGroup = ap.lane.primaryGroup ?: usable.minByOrNull { it.maneuver.rank }?.signalGroup
            val primary = links.firstOrNull { it.signalGroup == primaryGroup } ?: links.firstOrNull()
            val limit = ap.model.speedLimitFor(ap.lane)
            var advice = Glosa.advise(distNow, speed, primary?.forecast?.takeIf { fresh }, cfg, limit)
            if (!cfg.glosa && advice.kind != AdviceKind.NONE) {
                advice = Advice(AdviceKind.NONE, 0.0, 0.0, advice.etaS, advice.arrivalColor, advice.marginS, null,
                    advice.nextOpenS, advice.windows, advice.confident)
            }
            approachView = ApproachView(
                intersectionId = ap.model.id, intersectionName = ap.model.name,
                laneId = ap.lane.id, laneName = ap.lane.lane.name, laneKind = ap.lane.lane.kind,
                distM = distNow, lateralM = ap.lateralM,
                primary = primary, links = links, advice = advice, speedLimitMps = limit,
                dataAgeS = ageS, fresh = fresh, rsuClock = primary?.forecast?.rsuClock ?: false,
                spatStatus = rec?.state?.status, trace = approach.trace(),
                waitedS = ride.waitedAtCurrentSignal(), inheritedLinks = !own && usable.isNotEmpty(),
            )
            sceneModel = ap.model
            val v = ap.x; val w = ap.y
            val c = course
            riderX = if (est != null) v + est.eastM else if (c != null) v + speed * dtFix * sin(Math.toRadians(c)) else v
            riderY = if (est != null) w + est.northM else if (c != null) w + speed * dtFix * cos(Math.toRadians(c)) else w
        }

        // --- nearest intersection (for the idle state and the minimap when not on a lane)
        var nearest: NearbyIntersection? = null
        var nearestModel: IntersectionModel? = null
        if (hasFix && lat != null && lon != null) {
            var bestD = Double.MAX_VALUE
            for (m in store.near(lat, lon, 600.0)) {
                val d = Geo.distanceM(lat, lon, m.refLat, m.refLon)
                if (d < bestD) { bestD = d; nearestModel = m }
            }
            nearestModel?.let { m ->
                val rel = course?.let { Geo.angleDiff(Geo.bearingDeg(lat, lon, m.refLat, m.refLon), it) }
                nearest = NearbyIntersection(m.id, m.name, bestD, rel, store.spat(m.id) != null)
            }
            if (sceneModel == null && nearestModel != null && bestD <= 130.0) {
                sceneModel = nearestModel
                val xy = nearestModel.toLocal(lat, lon)
                riderX = xy[0]; riderY = xy[1]
            }
        }

        // --- scene
        var scene: SceneView? = null
        sceneModel?.let { m ->
            val rec = store.spat(m.id)
            val fresh = rec != null && (nowMs - rec.rxMs) / 1000.0 <= cfg.spatMaxAgeS
            val colors = HashMap<Int, SignalColor>()
            fun colorOf(group: Int?): SignalColor? {
                if (group == null || rec == null || !fresh) return null
                return colors.getOrPut(group) { SignalPredictor.forecast(rec.state, group, rec.rxMs, nowMs)?.color ?: SignalColor.UNKNOWN }
            }
            val lanes = m.lanes.map { lg ->
                val g = when (lg.role) {
                    LaneGeo.Role.INGRESS -> lg.primaryGroup ?: inheritedLinks(m, lg).minByOrNull { it.maneuver.rank }?.signalGroup
                    LaneGeo.Role.CROSSWALK -> lg.links.firstNotNullOfOrNull { it.signalGroup }
                    else -> null
                }
                SceneLane(lg, colorOf(g), ap != null && ap.lane.id == lg.id)
            }
            val trail = ride.trail().map { p -> m.toLocal(p[1], p[2]) }
            val vehicles = if (cfg.showCams) hub.vehicles(nowMs).mapNotNull { v ->
                val xy = m.toLocal(v.lat, v.lon)
                if (abs(xy[0]) > m.radiusM + 120 || abs(xy[1]) > m.radiusM + 120) null
                else SceneVehicle(xy[0], xy[1], v.headingDeg, v.stationType)
            } else emptyList()
            val hazards = hub.hazards(nowMs).mapNotNull { h ->
                val xy = m.toLocal(h.lat, h.lon)
                if (abs(xy[0]) > m.radiusM + 200 || abs(xy[1]) > m.radiusM + 200) null else SceneHazard(xy[0], xy[1], h.cause)
            }
            scene = SceneView(m, lanes, riderX, riderY, course, trail, vehicles, hazards)
        }

        // --- alerts
        val alerts = ArrayList<HudAlert>()
        if (fix == null || fixAgeS >= 6.0) alerts += HudAlert(AlertKind.GPS_LOST, 2)
        else if (ride.accuracyM > 25.0) alerts += HudAlert(AlertKind.GPS_POOR, 1)
        approachView?.let { a ->
            val st = a.spatStatus
            if (a.dataAgeS == null) alerts += HudAlert(AlertKind.SIGNAL_NO_SPAT, 0)
            else if (!a.fresh) alerts += HudAlert(AlertKind.DATA_STALE, 1)
            if (st != null) {
                fun flag(bit: Int) = (st shr (15 - bit)) and 1 == 1
                if (flag(org.opentrafficmap.receiver.cits.IntersectionState.FLAG_FAILURE_FLASH)) alerts += HudAlert(AlertKind.SIGNAL_FLASH, 2)
                if (flag(org.opentrafficmap.receiver.cits.IntersectionState.FLAG_FAILURE_MODE)) alerts += HudAlert(AlertKind.SIGNAL_FAILURE, 2)
                if (flag(org.opentrafficmap.receiver.cits.IntersectionState.FLAG_OFF)) alerts += HudAlert(AlertKind.SIGNAL_OFF, 1)
            }
        }
        if (hasFix && lat != null && lon != null) {
            val seen = HashSet<String>()
            for (h in hub.hazards(nowMs)) {
                val d = Geo.distanceM(lat, lon, h.lat, h.lon)
                val radius = min(cfg.hazardRadiusM, (h.relevanceM ?: Int.MAX_VALUE) * 1.5)
                if (d > radius) continue
                seen += h.key
                val rel = course?.let { Geo.angleDiff(Geo.bearingDeg(lat, lon, h.lat, h.lon), it) }
                alerts += HudAlert(AlertKind.HAZARD, if (d < 150) 2 else 1, d, rel, h.cause, "hazard:" + h.key)
                if (knownHazards.add(h.key)) post(HudEvent.NewHazard(h.cause, d))
            }
            knownHazards.retainAll(seen)
        }
        alerts.sortWith(compareByDescending<HudAlert> { it.severity }.thenBy { it.distM ?: 0.0 })

        trackEvents(approachView, nowMs)

        return HudSnapshot(
            nowMs = nowMs, config = cfg, hasFix = hasFix, fixAgeS = fixAgeS, accuracyM = ride.accuracyM,
            speedMps = speed, accelMps2 = est?.accelMps2 ?: if (hasFix) ride.accelMps2 else 0.0, courseDeg = course, lat = lat, lon = lon,
            ride = ride.stats(nowMs), climbM = ride.climbM, series = ride.series, crossings = ride.crossings,
            approach = approachView, nearest = nearest, scene = scene, hub = hub.stats(nowMs), alerts = alerts,
            modelCount = store.size,
            nearestRsuM = if (lat != null && lon != null) hub.nearestRsu(lat, lon)?.second else null,
            fused = est != null,
        )
    }

    private fun trackEvents(a: ApproachView?, nowMs: Long) {
        if (a == null) { evColor = null; evAdvice = AdviceKind.NONE; evApproachKey = 0; return }
        val key = (a.intersectionId.toLong() shl 20) or a.laneId.toLong()
        if (key != evApproachKey) { evApproachKey = key; evColor = null; evAdvice = AdviceKind.NONE; evLastCueKind = AdviceKind.NONE }

        val color = a.primary?.forecast?.color?.takeIf { a.fresh }
        if (color != null && evColor != null && color != evColor && a.distM in -2.0..220.0 && color != SignalColor.UNKNOWN) {
            post(HudEvent.LightChanged(color, a.distM))
        }
        if (color != null) evColor = color

        val kind = a.advice.kind
        if (kind != evAdvice) { evAdvice = kind; evAdviceSince = nowMs; evAdviceCued = false }
        if (!evAdviceCued && nowMs - evAdviceSince >= 1500 && nowMs - evLastCue >= 8000) {
            val cue = when (kind) {
                AdviceKind.SLOW_DOWN, AdviceKind.SPEED_UP, AdviceKind.STOP, AdviceKind.CLEAR -> true
                AdviceKind.HOLD -> evLastCueKind == AdviceKind.SLOW_DOWN || evLastCueKind == AdviceKind.SPEED_UP
                else -> false
            }
            evAdviceCued = true
            if (cue) {
                post(HudEvent.AdviceChanged(kind, a.advice.loMps, a.advice.hiMps))
                evLastCue = nowMs; evLastCueKind = kind
            }
        }
    }
}
