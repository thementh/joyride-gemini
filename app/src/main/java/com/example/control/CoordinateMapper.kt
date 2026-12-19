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
