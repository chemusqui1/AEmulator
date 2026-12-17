/* Added for AEmulator X, 2026-10-20: key mapping editor over the guest screen. GPL-3.0; see LICENSE and NOTICE.md. */
/*
 * OneAEmu, 2026-12-17: ported by hand from AEmulator X 2758a311 (carolasa62). Positions go through GuestScreen, which knows
 * the part of the guest screen this view shows; the colours follow One UI's blue.
 */
package app.aemu.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import app.aemu.core.KeyMap

/**
 * Shown only while the key mapping is edited: the tap spots as labelled circles, the joystick as a ring. A tap asks
 * for a key for that spot ([onPick]), a long press removes the nearest spot ([onRemove]). [screen] converts between this
 * view (laid over it, same size) and guest pixels.
 */
@SuppressLint("ViewConstructor")
class KeymapOverlayView(
    ctx: Context,
    private val screen: GuestScreen,
    private val onPick: (Int, Int) -> Unit,
    private val onRemove: (Int, Int) -> Unit,
) : View(ctx) {
    var map: KeyMap = KeyMap()
        set(v) { field = v; invalidate() }
    /** the spot waiting for its key, drawn hollow */
    var waiting: Pair<Int, Int>? = null
        set(v) { field = v; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 0x38, 0x7A, 0xF0) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(230, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 4f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private val shade = Paint().apply { color = Color.argb(70, 0, 0, 0) }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { onPick(screen.guestX(e.x), screen.guestY(e.y)); return true }
        override fun onLongPress(e: MotionEvent) { onRemove(screen.guestX(e.x), screen.guestY(e.y)) }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean = gestures.onTouchEvent(e)

    override fun onDraw(c: Canvas) {
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shade)
        val r = 24f * resources.displayMetrics.density
        text.textSize = 12f * resources.displayMetrics.scaledDensity
        map.stick?.let { s ->
            val sr = screen.viewX(s.x + s.r) - screen.viewX(s.x)
            val x = screen.viewX(s.x); val y = screen.viewY(s.y)
            c.drawCircle(x, y, sr, ring)
            c.drawCircle(x, y, r * 0.6f, fill)
            c.drawText("WASD", x, y - sr - 8f, text)
        }
        for (t in map.taps) {
            val x = screen.viewX(t.x); val y = screen.viewY(t.y)
            c.drawCircle(x, y, r, fill)
            c.drawCircle(x, y, r, ring)
            c.drawText(KeyMap.label(t.key).removePrefix("BUTTON_").take(6), x, y + text.textSize / 3, text)
        }
        waiting?.let { (gx, gy) -> c.drawCircle(screen.viewX(gx), screen.viewY(gy), r, ring) }
    }
}
