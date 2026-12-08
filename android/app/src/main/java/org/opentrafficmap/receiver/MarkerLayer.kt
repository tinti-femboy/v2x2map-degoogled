package org.opentrafficmap.receiver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Frame markers, CAM vehicle markers + paths and the own-track line, rendered
 * through MapLibre GeoJSON sources. All methods must be called on the main thread.
 *
 * State is kept here (not in the style) so [attach] can rebuild every source,
 * layer and image after the base style is switched.
 */
class MarkerLayer(private val context: Context) {

    private class Entry(val feature: Feature, val createdMs: Long)
    private class Cam(var feature: Feature, var icon: Bitmap, var lastSeen: Long)

    private var style: Style? = null
    private val handler = Handler(Looper.getMainLooper())

    private val entries = ArrayDeque<Entry>()
    private val cams    = mutableMapOf<Long, Cam>()

    private val pathPoints   = mutableMapOf<Long, MutableList<Point>>()
    private val pathLastSeen = mutableMapOf<Long, Long>()
    private val ownTrack     = mutableListOf<Point>()

    private var dirty = false
    private val flushRunnable = Runnable { flush() }

    // ------------------------------------------------------------ style wiring

    /** (Re)create sources, layers and images in a freshly loaded style. */
    fun attach(style: Style) {
        this.style = style
        for (t in ItsG5Decoder.MsgType.values()) style.addImage(iconName(t), makeStaticIcon(t))
        for ((sid, c) in cams) style.addImage(camIcon(sid), c.icon)

        style.addSource(GeoJsonSource(SRC_PATHS))
        style.addSource(GeoJsonSource(SRC_OWN))
        style.addSource(GeoJsonSource(SRC_FRAMES))
        style.addSource(GeoJsonSource(SRC_CAMS))

        style.addLayer(LineLayer(LYR_PATHS, SRC_PATHS).withProperties(
            PropertyFactory.lineColor(ItsG5Decoder.MsgType.CAM.color),
            PropertyFactory.lineWidth(3f),
            PropertyFactory.lineOpacity(0.63f)))
        style.addLayer(LineLayer(LYR_OWN, SRC_OWN).withProperties(
            PropertyFactory.lineColor(OWN_TRACK_COLOR),
            PropertyFactory.lineWidth(3f),
            PropertyFactory.lineOpacity(0.78f)))
        style.addLayer(SymbolLayer(LYR_FRAMES, SRC_FRAMES).withProperties(
            PropertyFactory.iconImage(Expression.get("icon")),
            PropertyFactory.iconRotate(Expression.get("hdg")),
            PropertyFactory.iconRotationAlignment("map"),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true)))
        style.addLayer(SymbolLayer(LYR_CAMS, SRC_CAMS).withProperties(
            PropertyFactory.iconImage(Expression.get("icon")),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true)))
        flush()
    }

    fun detach() { style = null; handler.removeCallbacks(flushRunnable) }

    private fun scheduleFlush() {
        dirty = true
        if (style == null) return
        // Coalesce bursts of frames into one GeoJSON update (~10 Hz).
        handler.removeCallbacks(flushRunnable)
        handler.postDelayed(flushRunnable, 100)
    }

    private fun flush() {
        val st = style ?: return
        if (!st.isFullyLoaded) return
        dirty = false
        st.getSourceAs<GeoJsonSource>(SRC_FRAMES)
            ?.setGeoJson(FeatureCollection.fromFeatures(entries.map { it.feature }))
        st.getSourceAs<GeoJsonSource>(SRC_CAMS)
            ?.setGeoJson(FeatureCollection.fromFeatures(cams.values.map { it.feature }))
        st.getSourceAs<GeoJsonSource>(SRC_PATHS)
            ?.setGeoJson(FeatureCollection.fromFeatures(
                pathPoints.values.filter { it.size >= 2 }
                    .map { Feature.fromGeometry(LineString.fromLngLats(it.toList())) }))
        st.getSourceAs<GeoJsonSource>(SRC_OWN)
            ?.setGeoJson(FeatureCollection.fromFeatures(
                if (ownTrack.size >= 2) listOf(Feature.fromGeometry(LineString.fromLngLats(ownTrack.toList())))
                else emptyList()))
    }

    // ------------------------------------------------------------- data in

    fun add(f: Frame) {
        val ll = f.latLon ?: return
        val pt = Point.fromLngLat(ll.second, ll.first)

        if (f.msgType == ItsG5Decoder.MsgType.CAM && f.stationId != null) {
            updatePath(f.stationId, pt)
            updateCamMarker(f, pt)
            return
        }

        val feat = Feature.fromGeometry(pt).apply {
            addStringProperty("icon", iconName(f.msgType))
            addNumberProperty("hdg", f.headingDeg ?: 0.0)
            addStringProperty("title", buildTitle(f))
            addStringProperty("snippet", buildSnippet(f))
        }
        entries.addLast(Entry(feat, System.currentTimeMillis()))
        prune()
        scheduleFlush()
    }

    private fun updateCamMarker(f: Frame, pt: Point) {
        val sid = f.stationId!!
        val bm  = makeCarIcon(f.speedMps, f.headingDeg)
        val feat = Feature.fromGeometry(pt).apply {
            addStringProperty("icon", camIcon(sid))
            addStringProperty("title", buildTitle(f))
            addStringProperty("snippet", buildSnippet(f))
        }
        val now = System.currentTimeMillis()
        val old = cams[sid]
        if (old == null) cams[sid] = Cam(feat, bm, now)
        else { old.feature = feat; old.icon = bm; old.lastSeen = now }
        style?.takeIf { it.isFullyLoaded }?.addImage(camIcon(sid), bm)
        scheduleFlush()
    }

    private fun updatePath(stationId: Long, pt: Point) {
        val pts = pathPoints.getOrPut(stationId) { mutableListOf() }
        pts.add(pt)
        if (pts.size > PATH_MAX_POINTS) pts.removeAt(0)
        pathLastSeen[stationId] = System.currentTimeMillis()
    }

    fun addOwnTrackPoint(lat: Double, lon: Double, max: Int) {
        ownTrack.add(Point.fromLngLat(lon, lat))
        while (ownTrack.size > max) ownTrack.removeAt(0)
        scheduleFlush()
    }

    fun clearOwnTrack() { ownTrack.clear(); scheduleFlush() }

    fun prune() {
        val now   = System.currentTimeMillis()
        val ttlMs = Prefs.markerTtlMinutes(context).toLong() * 60_000L
        var changed = false

        while (entries.isNotEmpty() && now - entries.first().createdMs > ttlMs) {
            entries.removeFirst(); changed = true
        }
        while (entries.size > MAX_MARKERS) { entries.removeFirst(); changed = true }

        val stalePaths = pathLastSeen.entries.filter { now - it.value > ttlMs }.map { it.key }
        for (sid in stalePaths) {
            pathPoints.remove(sid); pathLastSeen.remove(sid); changed = true
        }

        val staleCams = cams.entries.filter { now - it.value.lastSeen > ttlMs }.map { it.key }
        for (sid in staleCams) {
            cams.remove(sid)
            style?.takeIf { it.isFullyLoaded }?.removeImage(camIcon(sid))
            changed = true
        }

        if (changed) scheduleFlush()
    }

    fun clear() {
        entries.clear()
        pathPoints.clear(); pathLastSeen.clear()
        style?.takeIf { it.isFullyLoaded }?.let { st -> for (sid in cams.keys) st.removeImage(camIcon(sid)) }
        cams.clear()
        ownTrack.clear()
        scheduleFlush()
    }

    /** Title/snippet of a tapped feature, or null if it is not one of ours. */
    fun describe(f: Feature): Pair<String, String>? {
        if (!f.hasProperty("title")) return null
        return f.getStringProperty("title") to (f.getStringProperty("snippet") ?: "")
    }

    // ------------------------------------------------------------- icons

    private fun iconName(t: ItsG5Decoder.MsgType) = "ic-${t.name}"
    private fun camIcon(sid: Long) = "cam-$sid"

    private fun makeStaticIcon(t: ItsG5Decoder.MsgType): Bitmap {
        val resId = when (t) {
            ItsG5Decoder.MsgType.CAM    -> R.drawable.ic_marker_car
            ItsG5Decoder.MsgType.SPATEM -> R.drawable.ic_marker_trafficlight
            ItsG5Decoder.MsgType.MAPEM  -> R.drawable.ic_marker_intersection
            ItsG5Decoder.MsgType.DENM   -> R.drawable.ic_marker_hazard
            else                        -> R.drawable.ic_marker_dot
        }
        val d  = ContextCompat.getDrawable(context, resId)!!.mutate()
        DrawableCompat.setTint(d, t.color)
        val px = (36 * context.resources.displayMetrics.density).toInt()
        val bm = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, px, px)
        d.draw(Canvas(bm))
        return bm
    }

    /** Bitmap with pre-rotated car icon + speed text below.
     *  Rotation is baked in so the label stays horizontal on the map. */
    private fun makeCarIcon(speedMps: Double?, headingDeg: Double?): Bitmap {
        val dm      = context.resources.displayMetrics
        val iconPx  = (40 * dm.density).toInt()
        val hasSpd  = speedMps != null && speedMps > 0.5
        val textH   = if (hasSpd) (16 * dm.density).toInt() else 0
        val totalH  = iconPx + textH

        val bm = Bitmap.createBitmap(iconPx, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bm)

        val carD = ContextCompat.getDrawable(context, R.drawable.ic_marker_car)!!.mutate()
        DrawableCompat.setTint(carD, ItsG5Decoder.MsgType.CAM.color)
        canvas.save()
        canvas.rotate(headingDeg?.toFloat() ?: 0f, iconPx / 2f, iconPx / 2f)
        carD.setBounds(0, 0, iconPx, iconPx)
        carD.draw(canvas)
        canvas.restore()

        if (hasSpd) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize  = 10 * dm.density
                textAlign = Paint.Align.CENTER
                color     = 0xFFFFFFFF.toInt()
                setShadowLayer(1.5f * dm.density, 0f, 0.5f * dm.density, 0xFF000000.toInt())
            }
            canvas.drawText("%.0f km/h".format(speedMps!! * 3.6),
                             iconPx / 2f, iconPx + 11 * dm.density, paint)
        }

        return bm
    }

    private fun buildTitle(f: Frame): String {
        val sid = f.stationId?.let { "#%08x".format(it.toInt()) } ?: ""
        return if (sid.isEmpty()) "${f.msgType.short} frame #${f.seq}"
               else "${f.msgType.short} $sid"
    }

    private fun buildSnippet(f: Frame): String {
        val (lat, lon) = f.latLon ?: return "len=${f.len}"
        val sb = StringBuilder()
        sb.append("lat=%.6f  lon=%.6f\n".format(lat, lon))
        f.speedMps?.takeIf { it > 0.5 }?.let { sb.append("speed=%.1f km/h\n".format(it * 3.6)) }
        f.headingDeg?.let { sb.append("hdg=%.0f°\n".format(it)) }
        sb.append("len=${f.len}")
        return sb.toString()
    }

    companion object {
        const val LYR_FRAMES = "v2x-frames"
        const val LYR_CAMS   = "v2x-cams"
        private const val LYR_PATHS  = "v2x-paths"
        private const val LYR_OWN    = "v2x-own-track"
        private const val SRC_FRAMES = "v2x-frames-src"
        private const val SRC_CAMS   = "v2x-cams-src"
        private const val SRC_PATHS  = "v2x-paths-src"
        private const val SRC_OWN    = "v2x-own-track-src"
        private const val OWN_TRACK_COLOR = 0xFF2196F3.toInt()
        private const val MAX_MARKERS     = 500
        private const val PATH_MAX_POINTS = 50
    }
}
