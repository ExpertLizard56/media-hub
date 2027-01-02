package app.music.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.setFrom
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**

 * One side of the player's cover cube, drawn in 3D (Oct 13). Every corner of the cube's

 * outline on screen is rounded like a cover's own corners: the outer ones, and the ones at the top

 * and bottom of the edge two sides share, which squared-off covers left sharp and rounded covers

 * left a notch in. Each side works out the whole outline (its own corners and the side next to

 * it), so both trim to the same rounded shape and meet flush.

 *

 * [turn]: 0 facing, -1 a whole side to the left, 1 to the right; the cube turns on the edge this

 * side shares with the one coming in. [away]: how far the cube backs off mid-turn (1 = not at all).

 * [content] is the cover, square-cornered: the rounding is the outline's.

 */

@Composable
fun CubeFace(
    turn: Float,
    away: Float,
    modifier: Modifier = Modifier,
    corner: Dp = 8.dp,
    content: @Composable () -> Unit,
) {
    val cover = rememberGraphicsLayer()

    Box(modifier) {
        // The cover, recorded but not shown as it is.

        Box(

            Modifier.fillMaxSize().drawWithContent { cover.record { this@drawWithContent.drawContent() } },

        ) { content() }

        // Drawn a little past the side's own area (the outline can reach past it), offscreen, so the

        // shading and the trimming touch only this side.

        Canvas(

            Modifier.fillMaxSize()
                .layout { measurable, constraints ->

                    val m = Margin.roundToPx()

                    val w = constraints.maxWidth + 2 * m

                    val h = constraints.maxHeight + 2 * m

                    val p = measurable.measure(

                        constraints.copy(minWidth = w, maxWidth = w, minHeight = h, maxHeight = h),

                    )

                    layout(constraints.maxWidth, constraints.maxHeight) { p.place(-m, -m) }
                }
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },

        ) {
            val m = Margin.toPx()

            translate(m, m) { drawSide(cover, turn, away, corner.toPx(), size.width - 2 * m, size.height - 2 * m) }
        }
    }
}

private fun DrawScope.drawSide(cover: GraphicsLayer, turn: Float, away: Float, corner: Float, w: Float, h: Float) {
    val side = CubeSide(turn, away, w, h)

    if (!drawCover(cover, side)) return

    // Everything outside the rounded outline is cleared (a drawn edge, so it's smooth).

    val outside = Path().apply {
        fillType = PathFillType.EvenOdd

        addRect(Rect(-w, -h, 2 * w, 2 * h))

        addPath(roundedPolygon(side.outline(), corner * away))
    }

    drawPath(outside, Color.Black, blendMode = BlendMode.Clear)
}

/** The cover's square mapped onto where the side is on screen; the turning side gets less light. */

private fun DrawScope.drawCover(cover: GraphicsLayer, side: CubeSide): Boolean {
    val matrix = android.graphics.Matrix()

    if (!matrix.setPolyToPoly(side.source, 0, side.destination, 0, 4)) return false

    drawContext.canvas.save()

    drawContext.transform.transform(Matrix().apply { setFrom(matrix) })

    drawLayer(cover)

    if (side.shade > 0.005f) {
        drawRect(Color.Black.copy(alpha = side.shade), side.shadeAt, side.shadeSize, blendMode = BlendMode.SrcAtop)
    }

    drawContext.canvas.restore()

    return true
}

/**

 * Where one side of the cube is on screen for a [turn] (0 facing, -1 a whole side to the left, 1 to

 * the right): its corners, the outline it shares with the side next to it, and the cover's square

 * as it lands, a hair past the shared edge so the two sides overlap there instead of showing a seam.

 */

private class CubeSide(private val turn: Float, private val away: Float, private val w: Float, private val h: Float) {

    private val sign = if (turn < 0f) -1f else 1f

    // The shared edge, in this side's own coordinates.

    private val pivot = if (turn < 0f) w else 0f

    // How far away the eye is: the perspective.

    private val camera = 3f * w

    private val angle = turn * PI.toFloat() / 2

    // This side spans dx -w..0 (shared edge on its right) or 0..w (on its left).

    private val left = if (turn < 0f) -w else 0f

    private val right = if (turn < 0f) 0f else w

    private val l = if (turn > 0f) left - OVERLAP else left

    private val r = if (turn < 0f) right + OVERLAP else right

    /** Where a point lands on screen: dx across from the shared edge, on a side turned by [a]. */

    fun at(dx: Float, y: Float, a: Float): Offset {
        val xr = dx * cos(a)

        val zr = -dx * sin(a)

        val k = camera / (camera - zr) * away

        return Offset(pivot + xr * k, h / 2 + (y - h / 2) * k)
    }

    /**

     * This side's four corners; turned, also those of the side next to it (a quarter turn further,

     * on the far side of the shared edge), as one outline: both sides trim to the same round shape.

     */

    fun outline(): List<Offset> {
        val mine = corners(left, right, angle)

        if (turn == 0f) return mine

        return convexHull(mine + corners(-right, -left, angle - sign * PI.toFloat() / 2))
    }

    /** The cover's square, in its own coordinates, and where its corners land on screen. */

    val source: FloatArray = floatArrayOf(l - left, 0f, r - left, 0f, r - left, h, l - left, h)

    val destination: FloatArray = FloatArray(8).also { d ->

        corners(l, r, angle).forEachIndexed { i, p ->

            d[2 * i] = p.x

            d[2 * i + 1] = p.y
        }
    }

    /** Turned away, the side gets less light. */

    val shade: Float = (abs(angle) / (PI.toFloat() / 2)).coerceIn(0f, 1f) * 0.55f

    val shadeAt: Offset = Offset(l - left, 0f)

    val shadeSize: Size = Size(r - l, h)

    private fun corners(l: Float, r: Float, a: Float): List<Offset> =

        listOf(at(l, 0f, a), at(r, 0f, a), at(r, h, a), at(l, h, a))
}

/** How far past the shared edge a side draws, so the two sides meet without a seam. */

private const val OVERLAP = 1.5f

/**

 * The polygon with each corner rounded: the curve starts [round] along each side from the corner

 * (as far as a cover's own corner curve does), less where a side is too short for it.

 */

private fun roundedPolygon(points: List<Offset>, round: Float): Path {
    val path = Path()

    val n = points.size

    if (n < 3) return path

    for (i in 0 until n) {
        val p = points[(i - 1 + n) % n]

        val v = points[i]

        val q = points[(i + 1) % n]

        val lp = hypot(p.x - v.x, p.y - v.y)

        val lq = hypot(q.x - v.x, q.y - v.y)

        val l = minOf(round, lp / 2, lq / 2)

        val a = if (lp > 0f) v + (p - v) * (l / lp) else v

        val b = if (lq > 0f) v + (q - v) * (l / lq) else v

        if (i == 0) path.moveTo(a.x, a.y) else path.lineTo(a.x, a.y)

        path.quadraticTo(v.x, v.y, b.x, b.y)
    }

    path.close()

    return path
}

/** The convex hull, corners in order (Andrew's monotone chain); near-duplicate corners dropped. */

private fun convexHull(points: List<Offset>): List<Offset> {
    val pts = points.sortedWith(compareBy({ it.x }, { it.y }))

    fun cross(o: Offset, a: Offset, b: Offset) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    val lower = mutableListOf<Offset>()

    for (p in pts) {
        while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0f) lower.removeAt(lower.size - 1)

        lower.add(p)
    }

    val upper = mutableListOf<Offset>()

    for (p in pts.reversed()) {
        while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0f) upper.removeAt(upper.size - 1)

        upper.add(p)
    }

    val hull = lower.dropLast(1) + upper.dropLast(1)

    // Corners closer than half a pixel (a side seen edge-on) count as one.

    return hull.filterIndexed { i, p -> i == 0 || (p - hull[i - 1]).getDistance() > 0.5f }
}

/** How far past its edges a side may draw. */

private val Margin = 32.dp
