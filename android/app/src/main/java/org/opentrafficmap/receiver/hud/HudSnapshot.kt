package org.opentrafficmap.receiver.hud

import org.opentrafficmap.receiver.DenmParser
import org.opentrafficmap.receiver.cits.LaneKind
import org.opentrafficmap.receiver.cits.SignalColor

/** One signal group that governs the lane the rider is on, with the manoeuvres it covers. */
class LinkView(
    val signalGroup: Int,
    val maneuvers: List<Maneuver>,
    val forecast: SignalForecast?,
)

/** Everything the HUD shows about the approach the rider is on. */
class ApproachView(
    val intersectionId: Int,
    val intersectionName: String?,
    val laneId: Int,
    val laneName: String?,
    val laneKind: LaneKind,
    /** Metres to the stop line, dead-reckoned to the snapshot time. */
    val distM: Double,
    val lateralM: Double,
    /** The group the advice is based on. */
    val primary: LinkView?,
    /** All groups of this lane, straight first. */
    val links: List<LinkView>,
    val advice: Advice,
    val speedLimitMps: Double?,
    /** Age of the SPAT message in use; null when none was ever received. */
    val dataAgeS: Double?,
    val fresh: Boolean,
    val rsuClock: Boolean,
    val spatStatus: Int?,
    val trace: List<TracePoint>,
    val waitedS: Double,
    /** Links were taken from another lane of the same approach. */
    val inheritedLinks: Boolean,
)

class SceneLane(val geo: LaneGeo, val color: SignalColor?, val matched: Boolean)
class SceneVehicle(val x: Double, val y: Double, val headingDeg: Double?, val stationType: Int?)
class SceneHazard(val x: Double, val y: Double, val cause: DenmParser.Cause?)

/** Geometry for the intersection drawing, all in the intersection's local metres. */
class SceneView(
    val model: IntersectionModel,
    val lanes: List<SceneLane>,
    val riderX: Double,
    val riderY: Double,
    val riderHeadingDeg: Double?,
    val trail: List<DoubleArray>,
    val vehicles: List<SceneVehicle>,
    val hazards: List<SceneHazard>,
)

class NearbyIntersection(
    val id: Int,
    val name: String?,
    val distM: Double,
    /** Bearing relative to the rider's course, −180..180 (null if course unknown). */
    val relBearingDeg: Double?,
    val hasSpat: Boolean,
)

enum class AlertKind { HAZARD, SIGNAL_FLASH, SIGNAL_FAILURE, SIGNAL_OFF, SIGNAL_NO_SPAT, GPS_POOR, GPS_LOST, DATA_STALE }

class HudAlert(
    val kind: AlertKind,
    /** 0 info, 1 warning, 2 critical */
    val severity: Int,
    val distM: Double? = null,
    val relBearingDeg: Double? = null,
    val cause: DenmParser.Cause? = null,
    val key: String = kind.name,
)

/** Short, edge-triggered happenings for haptics, tones and speech. */
sealed class HudEvent {
    class LightChanged(val color: SignalColor, val distM: Double) : HudEvent()
    class AdviceChanged(val kind: AdviceKind, val loMps: Double, val hiMps: Double) : HudEvent()
    class NewHazard(val cause: DenmParser.Cause?, val distM: Double) : HudEvent()
    class Crossed(val color: SignalColor?) : HudEvent()
}

class HudSnapshot(
    val nowMs: Long,
    val config: HudConfig,
    val hasFix: Boolean,
    val fixAgeS: Double,
    val accuracyM: Double,
    val speedMps: Double,
    val accelMps2: Double,
    val courseDeg: Double?,
    val lat: Double?,
    val lon: Double?,
    val ride: RideStats,
    val climbM: Double,
    val series: List<SpeedSample>,
    val crossings: List<Crossing>,
    val approach: ApproachView?,
    val nearest: NearbyIntersection?,
    val scene: SceneView?,
    val hub: HubStats,
    val alerts: List<HudAlert>,
    val modelCount: Int,
    val nearestRsuM: Double?,
    /** Speed, heading and position come from GPS plus the motion sensors, not from GPS alone. */
    val fused: Boolean = false,
)
