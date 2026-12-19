package com.example.control

import android.content.Context
import android.graphics.PointF
import android.view.WindowManager

data class ScreenDimensions(
    val widthPx: Int,
    val heightPx: Int,
)

object CoordinateMapper {
    private const val NORM_MAX = 1000f

    fun currentScreenDimensions(context: Context): ScreenDimensions {
        val windowManager = context.getSystemService(WindowManager::class.java)
        val bounds = windowManager.maximumWindowMetrics.bounds // full display incl. system bars, same as the screenshot
        return ScreenDimensions(
            widthPx = bounds.width().coerceAtLeast(1),
            heightPx = bounds.height().coerceAtLeast(1),
        )
    }

    /**
     * Converts normalized 0..1000 screenshot coordinates into real screen pixel coordinates.
     */
    fun toScreenPixels(
        normX: Float,
        normY: Float,
        screen: ScreenDimensions,
    ): PointF {
        val clampedX = normX.coerceIn(0f, NORM_MAX)
        val clampedY = normY.coerceIn(0f, NORM_MAX)
        val px = (clampedX / NORM_MAX) * screen.widthPx
        val py = (clampedY / NORM_MAX) * screen.heightPx
        return PointF(
            px.coerceIn(0f, (screen.widthPx - 1).toFloat()),
            py.coerceIn(0f, (screen.heightPx - 1).toFloat()),
        )
    }
}

/** "Precision grid" option (default on). */
fun precisionGridOn(): Boolean =
    JoyrideSessionStore.state.value.voiceStage.quickToggles["Precision grid"] ?: true

/**
 * Draws a faint 0-1000 coordinate grid on the screenshot Gemini sees (never on the real screen):
 * thin lines every 50 units, stronger lines and number labels every 100, so it can read exact positions.
 */
fun drawPrecisionGrid(source: android.graphics.Bitmap): android.graphics.Bitmap {
    val bmp = if (source.isMutable) source else source.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
    val canvas = android.graphics.Canvas(bmp)
    val w = bmp.width.toFloat()
    val h = bmp.height.toFloat()
    val minor = android.graphics.Paint().apply {
        color = 0x44FF00FF
        strokeWidth = 1f
    }
    val major = android.graphics.Paint().apply {
        color = 0x99FF00FF.toInt()
        strokeWidth = 1.6f
    }
    val label = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = minOf(w, h) * 0.026f
        isFakeBoldText = true
        setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK)
    }
    for (i in 1..19) {
        val f = i / 20f
        val paint = if (i % 2 == 0) major else minor
        canvas.drawLine(f * w, 0f, f * w, h, paint)
        canvas.drawLine(0f, f * h, w, f * h, paint)
        if (i % 2 == 0) {
            val n = (i * 50).toString()
            canvas.drawText(n, f * w + 3f, label.textSize + 2f, label)
            canvas.drawText(n, 3f, f * h - 3f, label)
        }
    }
    return bmp
}
