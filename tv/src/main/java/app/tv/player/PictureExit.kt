package app.tv.player

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.SurfaceHolder
import android.view.SurfaceView
import app.hub.diagnostics.EventLog

/**
 * Logs in what order a film's picture is taken down once it ends or is left: the player let go, its
 * surface gone, the screen back at its own rate. Only watches, for [WATCH_MS]. An app can't see what goes
 * out over HDMI; on a rooted box a script can note that beside it, started by `on_demand_exit` (tv.md, Logging).
 * Main thread only.
 */
internal class PictureExit(
    context: Context,
    private val title: String,
    private val view: SurfaceView?,
) : SurfaceHolder.Callback, DisplayManager.DisplayListener {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val since = SystemClock.elapsedRealtime()
    private var rate = screenRate()

    /** Called before anything is let go. [range]: the film's, e.g. dolby_vision. */
    fun begin(range: String, ended: Boolean) {
        EventLog.event(
            "on_demand_exit",
            "title" to title,
            "range" to range,
            "ended" to ended,
            "screen" to rate,
            // Already gone when the whole app was left (the Home key).
            "surface" to (view?.holder?.surface?.isValid == true),
        )
        view?.holder?.addCallback(this)
        displays.registerDisplayListener(this, handler)
        handler.postDelayed(
            {
                view?.holder?.removeCallback(this)
                displays.unregisterDisplayListener(this)
            },
            WATCH_MS,
        )
    }

    fun step(what: String) = EventLog.event(
        "on_demand_exit_step",
        "title" to title,
        "what" to what,
        "ms" to SystemClock.elapsedRealtime() - since,
        "screen" to screenRate(),
    )

    private fun screenRate(): Float? = displays.getDisplay(Display.DEFAULT_DISPLAY)?.mode?.refreshRate

    override fun onDisplayChanged(displayId: Int) {
        if (displayId != Display.DEFAULT_DISPLAY) return
        val now = screenRate()
        if (now == rate) return
        rate = now
        step("screen_rate")
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) = step("surface_gone")

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun onDisplayAdded(displayId: Int) = Unit

    override fun onDisplayRemoved(displayId: Int) = Unit

    private companion object {
        const val WATCH_MS = 15_000L
    }
}
