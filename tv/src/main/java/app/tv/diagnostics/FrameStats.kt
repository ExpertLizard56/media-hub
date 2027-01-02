package app.tv.diagnostics

import android.app.Activity
import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import app.hub.diagnostics.EventLog

/**
 * Records how long each frame spends in each stage, from inside the app, and logs a summary
 * every [WINDOW] frames. Unlike adb's gfxinfo, it isn't skewed by how input is injected, and it
 * shows *which* stage is slow (input, animation, layout/measure, draw).
 *
 * Read with: adb logcat -s TV | grep frame_stats
 */
object FrameStats {
    private const val WINDOW = 120
    private const val NS_PER_MS = 1_000_000.0

    private val thread = HandlerThread("frame-stats").apply { start() }
    private val handler = Handler(thread.looper)

    private val total = LongArray(WINDOW)
    private val input = LongArray(WINDOW)
    private val animation = LongArray(WINDOW)
    private val layout = LongArray(WINDOW)
    private val draw = LongArray(WINDOW)
    private var count = 0

    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        val i = count
        total[i] = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        input[i] = metrics.getMetric(FrameMetrics.INPUT_HANDLING_DURATION)
        animation[i] = metrics.getMetric(FrameMetrics.ANIMATION_DURATION)
        layout[i] = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION)
        draw[i] = metrics.getMetric(FrameMetrics.DRAW_DURATION)
        count++
        if (count == WINDOW) {
            report()
            count = 0
        }
    }

    fun attach(activity: Activity) = activity.window.addOnFrameMetricsAvailableListener(listener, handler)

    fun detach(activity: Activity) = activity.window.removeOnFrameMetricsAvailableListener(listener)

    private fun report() {
        fun p(values: LongArray, pct: Int) = values.sorted()[(values.size - 1) * pct / 100] / NS_PER_MS
        fun avg(values: LongArray) = values.average() / NS_PER_MS
        fun ms(v: Double) = "%.1f".format(v)
        EventLog.event(
            "frame_stats",
            "frames" to WINDOW,
            "total_p50" to ms(p(total, 50)),
            "total_p90" to ms(p(total, 90)),
            "slow" to total.count { it > 16_700_000 },
            "input_avg" to ms(avg(input)),
            "anim_avg" to ms(avg(animation)),
            "layout_avg" to ms(avg(layout)),
            "draw_avg" to ms(avg(draw)),
            "layout_p90" to ms(p(layout, 90)),
            "draw_p90" to ms(p(draw, 90)),
        )
    }
}
