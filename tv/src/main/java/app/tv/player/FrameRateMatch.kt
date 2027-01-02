package app.tv.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import app.hub.diagnostics.EventLog
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Asks the screen to run at the film's own frame rate (24 a second on a 60 Hz screen judders).
 * Media3 only asks where the change is seamless, which over HDMI it never is; this asks for it
 * whatever it takes, and the box's own "Match content frame rate" setting decides.
 *
 * A TV goes black for a moment to change, so the film's start waits for it: [onSettled] is called once
 * the rate is known and the screen is at it, or isn't going to change. Main thread only, but for
 * [reading], [known] and [pictureTime].
 */
internal class FrameRateMatch(
    context: Context,
    private val handler: Handler,
    private val onSettled: () -> Unit,
) : SurfaceHolder.Callback, DisplayManager.DisplayListener {
    private val displays = context.getSystemService(DisplayManager::class.java)
    var view: SurfaceView? = null
        private set
    private var rate = 0f

    /** Waiting for the screen to change. */
    private var switching = false

    /** [onSettled] is still to come. */
    val waiting: Boolean get() = switching || settling
    private var settling = false

    /** Times of the pictures read, until there are enough to tell the rate; null once it's known. */
    private var times: ArrayList<Long>? = null

    fun attach(to: SurfaceView) {
        detach()
        view = to
        to.holder.addCallback(this)
        ask()
    }

    fun detach() {
        view?.holder?.removeCallback(this)
        view = null
    }

    /** Another file: its rate isn't known yet. */
    fun reset() {
        stopWaiting()
        rate = 0f
        synchronized(this) { times = ArrayList(READ) }
    }

    fun release() {
        stopWaiting()
        detach()
    }

    /** The file is being read from a new place: what's been read doesn't join up with it. */
    fun reading() = synchronized(this) { times?.clear() ?: Unit }

    /** The file says its rate. */
    fun known(fps: Float) {
        synchronized(this) {
            if (fps <= 0 || times == null) return
            times = null
        }
        handler.post { set(fps) }
    }

    /**
     * A picture has been read: most films don't say their rate, so it's told from these, before the
     * first is shown. They come in the order they're decoded in, not the one they're shown in.
     */
    fun pictureTime(timeUs: Long) {
        val fps = synchronized(this) {
            val read = times ?: return
            read += timeUs
            if (read.size < READ) return
            times = null
            // The last few in order may have ones missing between them that weren't read yet.
            measure(read.distinct().sorted().take(FRAMES))
        }
        if (fps != null) handler.post { set(fps) }
    }

    /**
     * The rate of the straight line through every picture's time. Some files have times a few
     * thousandths of a second off, and between only the first and last that hides 23.976 from 24.
     */
    private fun measure(shown: List<Long>): Float? {
        if (shown.size < 2) return null
        val gaps = shown.zipWithNext { a, b -> b - a }
        val usual = gaps.sorted()[gaps.size / 2].toDouble()
        // A picture left out of the file leaves a gap of two.
        val numbers = gaps.runningFold(0) { number, gap -> number + (gap / usual).roundToInt() }
        val middle = numbers.average()
        val middleTime = shown.average()
        val across = numbers.sumOf { (it - middle) * (it - middle) }
        val up = numbers.zip(shown).sumOf { (number, time) -> (number - middle) * (time - middleTime) }
        return (across * 1_000_000.0 / up).toFloat()
    }

    private fun set(fps: Float) {
        val near = RATES.minBy { abs(it - fps) }
        rate = if (abs(near - fps) < near * 0.01f) near else fps
        switching = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && willSwitch()
        EventLog.event("frame_rate_match", "fps" to rate, "measured" to fps, "screen" to screen()?.mode?.refreshRate, "switching" to switching)
        if (switching) {
            displays.registerDisplayListener(this, handler)
            handler.postDelayed(giveUp, SWITCH_LIMIT_MS)
        }
        ask()
        if (!switching) onSettled()
    }

    private fun ask() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || rate <= 0f) return
        val surface = view?.holder?.surface?.takeIf { it.isValid } ?: return
        surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
    }

    private fun screen(): Display? = displays.getDisplay(Display.DEFAULT_DISPLAY)

    /** The device's setting allows a change that shows, the screen isn't at the film's rate, and it could be. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun willSwitch(): Boolean {
        if (displays.matchContentFrameRateUserPreference != DisplayManager.MATCH_CONTENT_FRAMERATE_ALWAYS) return false
        val screen = screen() ?: return false
        val now = screen.mode
        return !fits(now) && screen.supportedModes.any {
            it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight && fits(it)
        }
    }

    /** Whether each picture is on the screen equally long in [mode]: 24 a second at 24, 48 or 120 Hz. */
    private fun fits(mode: Display.Mode): Boolean {
        val times = mode.refreshRate / rate
        return times > 0.9f && abs(times - times.roundToInt()) < times * RATE_ERROR
    }

    override fun onDisplayChanged(displayId: Int) {
        if (!switching || displayId != Display.DEFAULT_DISPLAY || screen()?.mode?.let(::fits) != true) return
        stopWaiting()
        settling = true
        handler.postDelayed(settled, PICTURE_BACK_MS)
    }

    /** The screen is at the film's rate, and the TV has had a moment to show a picture again. */
    private val settled = Runnable {
        settling = false
        EventLog.event("frame_rate_switched", "screen" to screen()?.mode?.refreshRate)
        onSettled()
    }

    /** It never changed: the film isn't kept waiting for it. */
    private val giveUp = Runnable {
        stopWaiting()
        EventLog.event("frame_rate_not_switched", "fps" to rate, "screen" to screen()?.mode?.refreshRate)
        onSettled()
    }

    private fun stopWaiting() {
        switching = false
        settling = false
        displays.unregisterDisplayListener(this)
        handler.removeCallbacks(giveUp)
        handler.removeCallbacks(settled)
    }

    override fun onDisplayAdded(displayId: Int) = Unit

    override fun onDisplayRemoved(displayId: Int) = Unit

    override fun surfaceCreated(holder: SurfaceHolder) = ask()

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) = Unit

    private companion object {
        /** Enough to tell 23.976 from 24 with times rounded to the millisecond, as MKV files have them. */
        const val FRAMES = 60
        const val READ = FRAMES + 16
        val RATES = listOf(24000 / 1001f, 24f, 25f, 30000 / 1001f, 30f, 50f, 60000 / 1001f, 60f)

        /** Under half of what's between 23.976 and 24. */
        const val RATE_ERROR = 0.0004f

        /** Longest a film waits for the screen to change. */
        const val SWITCH_LIMIT_MS = 4_000L

        /** From the box changing to the TV showing a picture again, about. */
        const val PICTURE_BACK_MS = 1_500L
    }
}
