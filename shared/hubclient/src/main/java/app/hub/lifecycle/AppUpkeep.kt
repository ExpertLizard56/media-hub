package app.hub.lifecycle

import android.os.SystemClock
import app.hub.diagnostics.DiagnosticsUploader
import app.hub.diagnostics.EventLog
import app.hub.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The upkeep every app does the same way (platform step 2, Oct 11): looking for updates and offering
 * them, installing them silently when the app is left, and sending its log to the hub. The app's
 * ViewModel makes one, calls [start] once, and passes on [onForeground], [onBackground] and
 * [networkUp]; the Update button calls [installUpdate]. What an app says to the person ("Updating
 * TV to …") stays in the app, through the callbacks.
 *
 * Both apps use one [Schedule] (the TV app's, proven on the boxes): a first look 10 s after start,
 * then every 12 h while open and on coming back after 5 min; a failed look is tried again every
 * minute, five times (that's what stopped missed updates on a phone on a VPN, Oct 1), and again when
 * the network comes up. The log goes a minute after start, every 30 min, and when the app's left.
 *
 * A developer device (a test phone or box, [Updater.developer]) looks every 30 s while the
 * app is open, and a new version goes in as soon as it's down, without leaving the app: when the app
 * isn't [busy] (Music: playing), after [beforeInstall]. Others are as above.
 */
class AppUpkeep(
    private val scope: CoroutineScope,
    private val updater: Updater,
    private val diagnostics: DiagnosticsUploader,
    private val schedule: Schedule = Schedule(),
) {
    data class Schedule(
        val firstUpdateCheckMs: Long = 10_000,
        val updateEveryMs: Long = 12 * 3_600_000L,
        val recheckOnReturnAfterMs: Long = 5 * 60_000L,
        val developerEveryMs: Long = 30_000,
        val retryEveryMs: Long = 60_000,
        val retries: Int = 5,
        val firstUploadMs: Long = 60_000,
        val uploadEveryMs: Long = 30 * 60_000L,
    )

    private val _updateReady = MutableStateFlow<String?>(null)

    /** A newer version, downloaded and checked, waiting to go in: its name, for the Update button. */
    val updateReady: StateFlow<String?> = _updateReady.asStateFlow()

    private var checking: Job? = null
    private var lastCheck = 0L

    @Volatile private var lastCheckFailed = false
    private var started = false

    @Volatile private var foreground = true
    private var busy: () -> Boolean = { false }
    private var beforeInstall: suspend () -> Unit = {}

    /**
     * Once, when the app's ViewModel starts. [busy] and [beforeInstall] are as for [onBackground]; a
     * developer device's at-once install uses them too.
     */
    fun start(busy: () -> Boolean = { false }, beforeInstall: suspend () -> Unit = {}) {
        if (started) return
        started = true
        this.busy = busy
        this.beforeInstall = beforeInstall
        if (updater.enabled) {
            scope.launch {
                delay(schedule.firstUpdateCheckMs)
                var sinceCheck = Long.MAX_VALUE
                while (true) {
                    if (sinceCheck >= schedule.updateEveryMs || (updater.developer && foreground)) {
                        check()
                        checking?.join()
                        sinceCheck = 0
                    }
                    if (updater.developer && foreground) installNow()
                    delay(schedule.developerEveryMs)
                    sinceCheck += schedule.developerEveryMs
                }
            }
        }
        if (diagnostics.enabled) {
            scope.launch {
                delay(schedule.firstUploadMs)
                while (true) {
                    diagnostics.upload()
                    delay(schedule.uploadEveryMs)
                }
            }
        }
    }

    /** The app came back: another look if the last was a while ago; an install may have happened. */
    fun onForeground() {
        foreground = true
        noteReady()
        if (lastCheck != 0L && SystemClock.elapsedRealtime() - lastCheck > schedule.recheckOnReturnAfterMs) check()
    }

    /**
     * The app was left: its log goes, and a waiting update goes in now if it needs nobody and the
     * app isn't [busy] (the Music app: playing). [beforeInstall] finishes anything the install would
     * cut off (the install ends the process), such as a save in progress.
     */
    fun onBackground(busy: () -> Boolean = this.busy, beforeInstall: suspend () -> Unit = this.beforeInstall) {
        foreground = false
        val upload = if (diagnostics.enabled) scope.launch { diagnostics.upload() } else null
        if (updater.ready == null || !updater.canInstallSilently) return
        if (busy()) {
            EventLog.event("update_install_deferred", "busy" to true, "version" to updater.readyVersion)
            return
        }
        scope.launch {
            // The install ends the process: the log goes first (it may be what explains a bad
            // update), but a hung upload can't hold the update up for more than a few seconds.
            withTimeoutOrNull(UPLOAD_BEFORE_INSTALL_MS) { upload?.join() }
            beforeInstall()
            updater.install()
        }
    }

    /** The network came up (app.hub.net.NetworkWatch): a look that failed without it is done again. */
    fun networkUp() {
        if (lastCheckFailed) check()
    }

    /**
     * The Update button. Nothing waiting: look again. Not allowed to install apps yet: tells the app
     * ([onNeedsPermission], to say what to do) and opens Android's setting. Otherwise
     * [onInstalling] with the version, and in it goes (the app is replaced and closes).
     */
    fun installUpdate(onNeedsPermission: () -> Unit, onInstalling: (version: String) -> Unit) {
        when {
            updater.ready == null -> {
                noteReady()
                check()
            }

            !updater.mayInstall -> {
                onNeedsPermission()
                updater.askToAllowInstalls()
            }

            else -> {
                onInstalling(updater.readyVersion.orEmpty())
                updater.install()
            }
        }
    }

    /** A look for an update, retried on failure; never two at once (one asked for meanwhile is dropped). */
    private fun check() {
        if (!updater.enabled || checking?.isActive == true) return
        checking = scope.launch {
            lastCheck = SystemClock.elapsedRealtime()
            var tries = 0
            var ok = updater.check()
            while (!ok && tries++ < schedule.retries) {
                delay(schedule.retryEveryMs)
                ok = updater.check()
            }
            lastCheckFailed = !ok
            noteReady()
        }
    }

    /** A developer device: a downloaded version goes in now, while the app's open, if nothing's in the way. */
    private suspend fun installNow() {
        if (updater.ready == null || !updater.canInstallSilently || busy()) return
        EventLog.event("update_install_developer", "version" to updater.readyVersion)
        beforeInstall()
        updater.install()
    }

    private companion object {
        const val UPLOAD_BEFORE_INSTALL_MS = 5_000L
    }

    private fun noteReady() {
        _updateReady.value = updater.readyVersion.takeIf { updater.ready != null }
    }
}
