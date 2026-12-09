package org.opentrafficmap.receiver.hud.ui

import android.graphics.Canvas
import android.graphics.Paint
import org.opentrafficmap.receiver.hud.Maneuver

/** Small shared pictograms. */
object Glyphs {

    /**
     * Manoeuvre arrow centred on (cx, cy), [size] px from centre to tip, [heading] degrees clockwise from
     * screen-up (0 for an upright pictogram, the lane direction for arrows painted on the road).
     */
    fun maneuver(k: Kit, c: Canvas, m: Maneuver, cx: Float, cy: Float, size: Float, heading: Float, color: Int) {
        c.save()
        c.translate(cx, cy)
        c.rotate(heading)
        val w = size * 0.32f
        val path = k.path
        path.reset()
        when (m) {
            Maneuver.RIGHT -> { path.moveTo(0f, size); path.lineTo(0f, -size * 0.1f); path.quadTo(0f, -size * 0.55f, size * 0.5f, -size * 0.55f) }
            Maneuver.LEFT -> { path.moveTo(0f, size); path.lineTo(0f, -size * 0.1f); path.quadTo(0f, -size * 0.55f, -size * 0.5f, -size * 0.55f) }
            Maneuver.UTURN -> { path.moveTo(size * 0.4f, size); path.lineTo(size * 0.4f, -size * 0.2f); path.quadTo(size * 0.4f, -size * 0.8f, 0f, -size * 0.8f); path.quadTo(-size * 0.4f, -size * 0.8f, -size * 0.4f, -size * 0.2f) }
            else -> { path.moveTo(0f, size); path.lineTo(0f, -size * 0.5f) }
        }
        k.strokePath(c, color, w, Paint.Cap.BUTT)
        val straight = m == Maneuver.STRAIGHT || m == Maneuver.UNKNOWN
        val tipX = when (m) { Maneuver.RIGHT -> size * 0.5f; Maneuver.LEFT -> -size * 0.5f; Maneuver.UTURN -> -size * 0.4f; else -> 0f }
        val tipY = when (m) { Maneuver.RIGHT, Maneuver.LEFT -> -size * 0.55f; Maneuver.UTURN -> -size * 0.2f; else -> -size * 0.5f }
        val tipHead = when (m) { Maneuver.RIGHT -> 90f; Maneuver.LEFT -> -90f; Maneuver.UTURN -> 180f; else -> 0f }
        k.arrow(c, tipX - (if (m == Maneuver.RIGHT) size * 0.18f else if (m == Maneuver.LEFT) -size * 0.18f else 0f),
            tipY - (if (straight) size * 0.12f else 0f), size * 0.46f, tipHead, color)
        c.restore()
    }
}
