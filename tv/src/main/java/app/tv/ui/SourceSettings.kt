package app.tv.ui

import android.app.Application
import app.hub.HubSettings
import app.hub.diagnostics.EventLog
import app.tv.AppContainer
import app.tv.hub.LoginShare
import app.tv.settings.XtreamCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Settings, Sources: where this device's channels come from (a provider's login, a playlist, a tuner,
 * the Media Hub), and sending a login between devices. [changed] loads the channels again; [notice]
 * says something along the bottom of the screen.
 */
class SourceSettings(
    private val app: Application,
    private val container: AppContainer,
    private val scope: CoroutineScope,
    private val notice: (String) -> Unit,
    private val changed: () -> Unit,
) {
    private val _shareCode = MutableStateFlow<String?>(null)

    /** The code another device can take this one's login with (Settings, Send login), while it's shown. */
    val shareCode: StateFlow<String?> = _shareCode.asStateFlow()

    /** Whether there's anywhere to get channels from. */
    fun any() = container.credentialStore.load() != null || container.sources.tuner != null || container.sources.playlist != null

    /** Settings, HDHomeRun and M3U Playlist as saved. */
    fun currentTuner() = container.sources.tuner
    fun currentPlaylist() = container.sources.playlist

    /** Settings, Media Hub: the hub in use, said plainly; null if none. */
    fun currentHub(): String? {
        val settings = container.hubSettings
        if (!settings.connected) return null
        val address = settings.homeUrl.ifEmpty { settings.remoteUrl }
        return "Connected to " + address.substringAfter("://")
    }

    /** Media Hub's Connect: joins the hub, then the app starts again with it; what went wrong, or null. */
    suspend fun connectHub(address: String, installCode: String): String? {
        val problem = container.hubSettings.pair(
            container.http,
            address,
            installCode,
            container.diagnostics.boxId,
            container.diagnostics.boxName,
        )
        if (problem == null) HubSettings.relaunch(app)
        return problem
    }

    /** Media Hub's Disconnect: the app starts again without one. */
    fun forgetHub() {
        container.hubSettings.forget()
        HubSettings.relaunch(app)
    }

    private var addJob: Job? = null

    /** HDHomeRun's Add: finds the tuner (or the hub) at [address], keeps it and loads the list again. */
    fun addTuner(address: String) = add(address, { container.findTuner(address) }) { tuner ->
        container.sources.tuner = tuner
        if (tuner.throughHub) "Found the HDHomeRun, through the Media Hub" else "Found the HDHomeRun"
    }

    /** M3U Playlist's Add: checks the link is a playlist, keeps it and loads the list again. */
    fun addPlaylist(link: String) = add(link, { container.checkPlaylist(link) }) { checked ->
        container.sources.playlist = checked
        "Found the playlist"
    }

    /** Checks what was typed, then keeps it; what went wrong is said in a notice. */
    private fun <T> add(typed: String, check: suspend () -> T, keep: (T) -> String) {
        if (addJob?.isActive == true) return
        notice("Looking at ${typed.trim()}…")
        addJob = scope.launch {
            val found = try {
                check()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                notFound(e)
                return@launch
            } catch (e: IllegalArgumentException) {
                // The address isn't one, or what's at it isn't a tuner or a playlist.
                notFound(e)
                return@launch
            }
            notice(keep(found))
            changed()
        }
    }

    /** What was typed found nothing: logged, and said. */
    private fun notFound(error: Exception) {
        EventLog.error("source_not_found", error)
        notice(error.message ?: "Couldn't reach that address")
    }

    fun removeTuner() {
        EventLog.event("tuner_removed")
        container.sources.tuner = null
        changed()
    }

    fun removePlaylist() {
        EventLog.event("playlist_removed")
        container.sources.playlist = null
        changed()
    }

    fun submitLogin(server: String, username: String, password: String) {
        val credentials = XtreamCredentials(
            serverUrl = XtreamCredentials.normalizeServerUrl(server),
            username = username.trim(),
            password = password.trim(),
        )
        container.credentialStore.save(credentials)
        changed()
    }

    /** Settings, Send login: a code for another device to take this box's login with (LoginShare). */
    fun shareLogin() {
        val logins = LoginShare.Logins(container.credentialStore.load(), container.sources.tuner, container.sources.playlist)
        if (logins.xtream == null && logins.tuner == null && logins.playlist == null) {
            return notice("There's no login on this box to send")
        }
        scope.launch {
            try {
                val code = container.loginShare.offer(logins)
                _shareCode.value = code
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                shareFailed(e)
            } catch (e: IllegalArgumentException) {
                shareFailed(e)
            } catch (e: GeneralSecurityException) {
                // The cipher for locking it isn't on this box.
                shareFailed(e)
            }
        }
    }

    /** A login that couldn't be sent: logged, and said on screen. */
    private fun shareFailed(error: Exception) {
        EventLog.error("login_share_failed", error)
        notice("Couldn't reach the hub to send the login")
    }

    fun closeLoginShare() {
        _shareCode.value = null
    }

    /**
     * Settings, Sources, From another device: the login another device sent, by its code; loads the
     * channels with it. What went wrong, or null. Goes on if the panel is closed: a code works once.
     */
    suspend fun takeLogin(code: String): String? = scope.async { takeSent(code) }.await()

    private suspend fun takeSent(code: String): String? {
        if (!container.hubSettings.connected) return CODE_NEEDS_HUB
        val logins = try {
            container.loginShare.take(code) ?: return CODE_REFUSED
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            return notTaken(e, "Couldn't reach the Media Hub, which holds the login.")
        } catch (e: IllegalArgumentException) {
            return notTaken(e, CODE_REFUSED)
        } catch (e: GeneralSecurityException) {
            // The wrong code (AEADBadTagException), or a cipher this box doesn't have.
            return notTaken(e, CODE_REFUSED)
        }
        logins.xtream?.let(container.credentialStore::save)
        logins.tuner?.let { container.sources.tuner = it }
        logins.playlist?.let { container.sources.playlist = it }
        changed()
        return null
    }

    /** A code that didn't turn into a login: logged, and [said] on the panel. */
    private fun notTaken(error: Exception, said: String): String {
        EventLog.error("login_take_failed", error)
        return said
    }

    /** Settings, IPTV Provider: the login as saved, to change. */
    fun currentLogin() = container.credentialStore.load()
}
