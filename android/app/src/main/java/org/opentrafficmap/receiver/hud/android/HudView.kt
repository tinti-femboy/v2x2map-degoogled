package org.opentrafficmap.receiver.hud.android

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import org.opentrafficmap.receiver.hud.HudSnapshot
import org.opentrafficmap.receiver.hud.HudTheme
import org.opentrafficmap.receiver.hud.ui.HudPalette
import org.opentrafficmap.receiver.hud.ui.HudRenderer
import org.opentrafficmap.receiver.hud.ui.HudText
import org.opentrafficmap.receiver.hud.ui.UiState
import kotlin.math.abs

/**
 * Full-screen canvas for the cycling HUD. All drawing is done by [HudRenderer]; this view only owns the
 * snapshot to draw, the page, and the touch handling: swipe sideways for the next page, tap the cross to
 * leave, tap the dots for the next page, long-press for the HUD settings.
 */
class HudView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    interface Listener {
        fun onHudClose()
        fun onHudSettings()
        fun onHudPage(page: Int)
    }

    var listener: Listener? = null

    var snapshot: HudSnapshot? = null
        set(v) { field = v; postInvalidateOnAnimation() }

    var page: Int = 0
        set(v) {
            val p = ((v % HudRenderer.PAGES) + HudRenderer.PAGES) % HudRenderer.PAGES
            if (p != field) { field = p; listener?.onHudPage(p) }
            invalidate()
        }

    var demo: Boolean = false
        set(v) { field = v; invalidate() }
    var theme: HudTheme = HudTheme.AUTO
        set(v) { field = v; invalidate() }
    var ambientDark: Boolean = true
        set(v) { if (field != v) { field = v; invalidate() } }
    var mirror: Boolean = false
        set(v) { field = v; invalidate() }

    /** A map lies behind this view and should show through the radar disc (set by the host once it follows the radar). */
    var mapBehind: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** Where the radar disc was drawn last (V2X page), in this view's pixels; null on other pages. */
    val radarDisc: org.opentrafficmap.receiver.hud.ui.NetworkPanels.RadarDisc? get() = renderer.radarDisc

    private val german = (context.resources.configuration.locales[0]?.language ?: "en") == "de"
    private val renderer = HudRenderer(context.resources.displayMetrics.density, HudText.of(german))

    private val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val x = if (mirror) width - e.x else e.x
            val dp = resources.displayMetrics.density
            // generous hit area around the cross: it is the one control that must work with gloves and bumps
            if (x < renderer.closeRect.right + 8 * dp && e.y < renderer.closeRect.bottom + 8 * dp) {
                listener?.onHudClose(); return true
            }
            // top-right corner: dots and demo badge
            if (e.y < renderer.closeRect.bottom + 8 * dp && x > width * 0.6f) { page += 1; return true }
            return false
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (e1 == null) return false
            val dx = e2.x - e1.x
            val dy = e2.y - e1.y
            if (abs(dx) > abs(dy) * 1.3f && abs(dx) > 48 * resources.displayMetrics.density) {
                val forward = if (mirror) dx > 0 else dx < 0
                page += if (forward) 1 else -1
                return true
            }
            return false
        }

        override fun onLongPress(e: MotionEvent) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            listener?.onHudSettings()
        }
    })

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "HUD"
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = detector.onTouchEvent(event) || super.onTouchEvent(event)

    override fun onDraw(canvas: Canvas) {
        val save = canvas.save()
        if (mirror) canvas.scale(-1f, 1f, width / 2f, height / 2f)
        renderer.draw(canvas, width.toFloat(), height.toFloat(), snapshot,
            UiState(page, demo, HudPalette.of(theme, ambientDark), drawingTime, System.currentTimeMillis(), mapBehind && !mirror))
        canvas.restoreToCount(save)
        // Pulses and sweeps run off the display's frame clock; the 10 Hz data tick alone would make them stutter.
        if (renderer.animating) postInvalidateOnAnimation()
    }
}
