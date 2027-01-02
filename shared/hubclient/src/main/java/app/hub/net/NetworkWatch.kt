package app.hub.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.hub.diagnostics.EventLog
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runs the app's "the network is back" actions (try the hub's route again, reload what failed,
 * retry a stuck song or channel) at the moment a network comes up and has been checked to reach
 * the internet: on the not-working → working edge only, not on every change of Wi-Fi signal.
 *
 * Started before the Wi-Fi was up (opened as the phone wakes), the Music app took the away route,
 * its song list failed and the song stayed failed until touched (Oct 11): this is what fixes that.
 * [start] once, from the app's onCreate; [onUp] from anywhere.
 */
object NetworkWatch {
    private val actions = CopyOnWriteArrayList<() -> Unit>()

    @Volatile private var started = false

    /** True while the default network works (as far as Android has checked). */
    @Volatile var up = false
        private set

    fun start(context: Context) {
        if (started) return
        started = true
        val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) {
                    up = false
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val working = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (!working || up) {
                        up = working
                        return
                    }
                    up = true
                    EventLog.event("network_up")
                    actions.forEach { action ->
                        runCatching(action).onFailure { EventLog.error("network_up_action_failed", it) }
                    }
                }
            })
        }.onFailure { EventLog.error("network_watch_failed", it) }
    }

    /** Runs [action] (on a background thread) each time the network comes up. Returns how to stop it. */
    fun onUp(action: () -> Unit): () -> Unit {
        actions += action
        return { actions -= action }
    }
}
