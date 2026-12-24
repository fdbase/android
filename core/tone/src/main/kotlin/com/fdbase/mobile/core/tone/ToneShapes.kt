package com.fdbase.mobile.core.tone

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.fdbase.mobile.core.tone.tokens.ToneTokens
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Concentric corner math per Tone UI v1.3 (`TN-BRAND-111`):
 * `innerRadius = max(outer - padding, 2.dp)`.
 */
fun concentricRadius(outer: Dp, padding: Dp): Dp {
    val diff = outer - padding
    return if (diff > 2.dp) diff else 2.dp
}

fun concentricShape(
    outer: Dp,
    padding: Dp,
    smoothing: Float = ToneTokens.CORNER_SMOOTHING,
): Shape = ToneSquircleShape(radius = concentricRadius(outer, padding), smoothing = smoothing)

@Immutable
internal data class ToneSquircleGeometry(
    val extentX: Float,
    val extentY: Float,
    val apex: Float,
    val c1x: Float,
    val c2x: Float,
    val c2y: Float,
) {
    companion object {
        fun compute(
            width: Float,
            height: Float,
            radiusPx: Float,
            smoothing: Float,
        ): ToneSquircleGeometry {
            val clampedSmoothing = smoothing.coerceIn(0f, 1f)
            val exponentK = 1.0 + (ToneTokens.SUPERELLIPSE_EXPONENT - 1.0) * (clampedSmoothing / 0.65)
            val lameP = 2.0.pow(exponentK)
            val invTwoOverP = 2.0 / lameP

            // Unit-quadrant superellipse Bezier fit:
            // Corner origin at (0, 0), entering from (1, 0) along horizontal edge,
            // passing through apex (m, m) and exiting to (0, 1) along vertical edge.
            val m = (1.0 - 0.5.pow(1.0 / lameP)).toFloat()
            val theta = 3.0 * PI / 8.0
            val qx = (1.0 - cos(theta).pow(invTwoOverP)).toFloat()
            val qy = (1.0 - sin(theta).pow(invTwoOverP)).toFloat()

            val c2y = ((qy - 0.125f * m) / 0.375f).coerceIn(0f, m)
            val c2x = (2f * m - c2y).coerceIn(m, 1f)
            val c1x = ((qx - 0.125f * (1f + m)) / 0.375f - c2x).coerceIn(c2x, 1f)

            val extentFactor = 1f + clampedSmoothing * 0.28f
            val ex = min(radiusPx * extentFactor, width / 2f)
            val ey = min(radiusPx * extentFactor, height / 2f)

            return ToneSquircleGeometry(
                extentX = ex,
                extentY = ey,
                apex = m,
                c1x = c1x,
                c2x = c2x,
                c2y = c2y,
            )
        }
    }
}

/**
 * G² continuous squircle corner shape matching CSS `superellipse(1.75)`
 * (`--tone-corner-smoothing: 0.65`).
 *
 * Uses exact two-segment cubic Bézier fitting per corner quadrant for the Lame superellipse
 * `|x|^p + |y|^p = 1` where `p = 2^(1 + (SUPERELLIPSE_EXPONENT - 1) * smoothing / 0.65)`.
 * At `smoothing = 0f`, `p = 2` (exact circular corner); at `smoothing = 0.65f`, `p = 2^1.75`.
 */
@Immutable
data class ToneSquircleShape(
    val radius: Dp,
    val smoothing: Float = ToneTokens.CORNER_SMOOTHING,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        if (size.width <= 0f || size.height <= 0f || radius <= 0.dp) {
            return Outline.Rectangle(Rect(Offset.Zero, size))
        }
        val minHalf = min(size.width, size.height) / 2f
        val radiusPx = with(density) { radius.toPx() }.coerceAtLeast(0f)
        if (radiusPx <= 0.01f) {
            return Outline.Rectangle(Rect(Offset.Zero, size))
        }
        if (radiusPx >= minHalf) {
            return Outline.Rounded(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    cornerRadius = CornerRadius(minHalf, minHalf),
                ),
            )
        }
        val clampedSmoothing = smoothing.coerceIn(0f, 1f)
        if (clampedSmoothing <= 0.001f || radius <= 2.dp) {
            return Outline.Rounded(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                ),
            )
        }

        val geom = ToneSquircleGeometry.compute(
            width = size.width,
            height = size.height,
            radiusPx = radiusPx,
            smoothing = clampedSmoothing,
        )
        val ex = geom.extentX
        val ey = geom.extentY
        val m = geom.apex
        val c1x = geom.c1x
        val c2x = geom.c2x
        val c2y = geom.c2y

        val w = size.width
        val h = size.height

        val path = Path().apply {
            // Top edge start (after top-left corner) -> top-right corner
            moveTo(ex, 0f)
            lineTo(w - ex, 0f)

            // Top-right corner: local (u, v) maps to (w - u * ex, v * ey)
            cubicTo(
                w - c1x * ex, 0f,
                w - c2x * ex, c2y * ey,
                w - m * ex, m * ey,
            )
            cubicTo(
                w - c2y * ex, c2x * ey,
                w, c1x * ey,
                w, ey,
            )

            // Right edge -> bottom-right corner
            lineTo(w, h - ey)

            // Bottom-right corner: local (u, v) maps to (w - v * ex, h - u * ey)
            cubicTo(
                w, h - c1x * ey,
                w - c2y * ex, h - c2x * ey,
                w - m * ex, h - m * ey,
            )
            cubicTo(
                w - c2x * ex, h - c2y * ey,
                w - c1x * ex, h,
                w - ex, h,
            )

            // Bottom edge -> bottom-left corner
            lineTo(ex, h)

            // Bottom-left corner: local (u, v) maps to (u * ex, h - v * ey)
            cubicTo(
                c1x * ex, h,
                c2x * ex, h - c2y * ey,
                m * ex, h - m * ey,
            )
            cubicTo(
                c2y * ex, h - c2x * ey,
                0f, h - c1x * ey,
                0f, h - ey,
            )

            // Left edge -> top-left corner
            lineTo(0f, ey)

            // Top-left corner: local (u, v) maps to (v * ex, u * ey)
            cubicTo(
                0f, c1x * ey,
                c2y * ex, c2x * ey,
                m * ex, m * ey,
            )
            cubicTo(
                c2x * ex, c2y * ey,
                c1x * ex, 0f,
                ex, 0f,
            )
            close()
        }
        return Outline.Generic(path)
    }
}

@Immutable
data class ToneShapes(
    val none: Shape = RectangleShape,
    val sm: Shape = ToneSquircleShape(ToneTokens.Radii.sm),
    val md: Shape = ToneSquircleShape(ToneTokens.Radii.md),
    val lg: Shape = ToneSquircleShape(ToneTokens.Radii.lg),
    val xl: Shape = ToneSquircleShape(ToneTokens.Radii.xl),
    val pill: Shape = CircleShape,
) {
    companion object {
        val Default: ToneShapes = ToneShapes()
    }
}
