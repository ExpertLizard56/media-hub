package app.tv.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Icons the Material set doesn't have, drawn on the same 24×24 grid so they sit alongside it.
 * Drawn in black; the Icon composable tints them to the row's colour.
 */
object AppIcons {

    /** Satellite dish on a stand: general cable/satellite channels. */
    val SatelliteDish: ImageVector by lazy {
        ImageVector.Builder("SatelliteDish", 24.dp, 24.dp, 24f, 24f).apply {
            // Bowl: a deep half-disc across the diagonal (3,6)→(13,16), bulging down-left, facing up-right.
            path(fill = SolidColor(Color.Black)) {
                moveTo(3f, 6f)
                arcTo(7.1f, 7.1f, 0f, isMoreThanHalf = false, isPositiveArc = false, 13f, 16f)
                close()
            }
            // Feed arm from the middle of the bowl out to the receiver (15% shorter than first drawn,
            //; the receiver moves in with it).
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(8f, 11f)
                lineTo(14.8f, 5.05f)
            }
            path(fill = SolidColor(Color.Black)) {
                moveTo(17.6f, 4.55f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 13.6f, 4.55f)
                arcTo(2f, 2f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.6f, 4.55f)
                close()
            }
            // Stand under the bowl.
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.5f, 15f)
                lineTo(5f, 21f)
                lineTo(11.5f, 21f)
                lineTo(9.5f, 16.5f)
            }
        }.build()
    }

    /** Rabbit-ears antenna: local over-the-air stations. */
    val RabbitEars: ImageVector by lazy {
        ImageVector.Builder("RabbitEars", 24.dp, 24.dp, 24f, 24f).apply {
            // Dome base.
            path(fill = SolidColor(Color.Black)) {
                moveTo(6f, 21f)
                arcTo(6f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, 18f, 21f)
                close()
            }
            // Two telescoping antennas.
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(11f, 16.5f)
                lineTo(5.5f, 3.5f)
                moveTo(13f, 16.5f)
                lineTo(18.5f, 3.5f)
            }
            // Ball tips.
            path(fill = SolidColor(Color.Black)) {
                moveTo(6.8f, 3.2f)
                arcTo(1.3f, 1.3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 4.2f, 3.2f)
                arcTo(1.3f, 1.3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 6.8f, 3.2f)
                close()
                moveTo(19.8f, 3.2f)
                arcTo(1.3f, 1.3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 17.2f, 3.2f)
                arcTo(1.3f, 1.3f, 0f, isMoreThanHalf = true, isPositiveArc = true, 19.8f, 3.2f)
                close()
            }
        }.build()
    }
}
