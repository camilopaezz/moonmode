package dev.camilo.st2mode.live

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Icon
import androidx.annotation.ColorInt
import androidx.core.content.ContextCompat
import androidx.core.graphics.createBitmap
import dev.camilo.st2mode.ble.AncMode
import dev.camilo.st2mode.ui.modeIcon

/**
 * The mode glyph inside a ring split into two halves, the left half for the left bud and
 * the right half for the right bud. Each half fills from the bottom up with that bud's
 * battery level over a dim track.
 */
internal object LiveStatusIcon {
    /** Stroke and glyph sizes as fractions of the ring's outer diameter. */
    private const val STROKE = 5f / 48
    /** The glyphs' strokes fit inside this box of the 48-unit viewport (waves are wide, not tall). */
    private const val GLYPH = 38f / 48

    /** Track alpha: the status bar keeps partial alpha, so the empty part reads as dim grey. */
    private const val TRACK_ALPHA = 70

    /** Each half stops short of the top and bottom so the two buds read as separate. */
    private const val GAP_DEGREES = 8f
    private const val HALF_SWEEP = 180f - 2 * GAP_DEGREES

    /**
     * The status bar chip icon. The status bar paints only the alpha channel and scales any
     * icon into a square slot, so the ring runs to the bitmap's edge.
     * Returns null when no bud level is known; the caller then shows the plain mode glyph.
     */
    fun small(context: Context, mode: AncMode?, left: Int?, right: Int?): Icon? {
        if (left == null && right == null) return null
        val size = 48
        val bitmap = createBitmap(size, size)
        draw(context, Canvas(bitmap), RectF(0f, 0f, size.toFloat(), size.toFloat()), Color.WHITE, mode, left, right)
        return Icon.createWithBitmap(bitmap)
    }

    private fun draw(
        context: Context,
        canvas: Canvas,
        box: RectF,
        @ColorInt ink: Int,
        mode: AncMode?,
        left: Int?,
        right: Int?,
    ) {
        val diameter = box.width()
        val glyphSize = diameter * GLYPH
        val glyph = ContextCompat.getDrawable(context, modeIcon(mode))!!.mutate()
        glyph.setTint(ink)
        val gl = (box.centerX() - glyphSize / 2).toInt()
        val gt = (box.centerY() - glyphSize / 2).toInt()
        glyph.setBounds(gl, gt, gl + glyphSize.toInt(), gt + glyphSize.toInt())
        glyph.draw(canvas)

        val stroke = diameter * STROKE
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
        }
        val track = Paint(fill).apply { alpha = TRACK_ALPHA }
        val oval = RectF(box).apply { inset(stroke / 2, stroke / 2) }
        // Angles run clockwise from 3 o'clock, so 90° is the bottom of the ring.
        val bottomLeft = 90f + GAP_DEGREES
        val bottomRight = 90f - GAP_DEGREES
        canvas.drawArc(oval, bottomLeft, HALF_SWEEP, false, track)
        canvas.drawArc(oval, bottomRight, -HALF_SWEEP, false, track)
        fraction(left).takeIf { it > 0 }?.let { canvas.drawArc(oval, bottomLeft, HALF_SWEEP * it, false, fill) }
        fraction(right).takeIf { it > 0 }?.let { canvas.drawArc(oval, bottomRight, -HALF_SWEEP * it, false, fill) }
    }

    private fun fraction(level: Int?) = (level ?: 0).coerceIn(0, 100) / 100f
}
