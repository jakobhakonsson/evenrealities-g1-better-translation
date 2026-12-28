package app.g1translate

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors
import kotlin.math.abs

/** The sound level, as a bar that grows from the centre to both sides. */
class LevelBar(context: Context, attributes: AttributeSet?) : View(context, attributes) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@LevelBar, com.google.android.material.R.attr.colorSecondaryContainer)
    }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@LevelBar, com.google.android.material.R.attr.colorPrimary)
    }
    private var drawn = 0f

    /** From 0 to 1. The bar glides there. */
    var level = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val radius = height / 2f
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, track)
        drawn += (level - drawn) * GLIDE
        if (abs(level - drawn) < 0.005f) drawn = level else postInvalidateOnAnimation()
        val half = width / 2f * drawn
        if (half > 0f) canvas.drawRoundRect(width / 2f - half, 0f, width / 2f + half, height.toFloat(), radius, radius, bar)
    }

    private companion object {
        /** The part of the remaining way that it moves in every frame. */
        const val GLIDE = 0.25f
    }
}
