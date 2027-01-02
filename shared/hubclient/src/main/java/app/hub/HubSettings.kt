package app.hub

import android.content.Context
import android.content.Intent
import app.hub.diagnostics.EventLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Which Media Hub this app uses, saved on the device (Nov 9): the apps carry no hub built in, so the same
 * public build works with anyone's hub, or none. An app joins a hub by its address and install code ([pair]): the
 * hub hands back its key, its certificate's fingerprint and its internet address (server/src/access.rs, /pair/).
 */
class HubSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("hub", Context.MODE_PRIVATE)

    val homeUrl: String get() = prefs.getString(HOME, "").orEmpty()
    val remoteUrl: String get() = prefs.getString(REMOTE, "").orEmpty()
    val connected: Boolean get() = homeUrl.isNotEmpty() || remoteUrl.isNotEmpty()

    /** The hub as saved now; an app builds it once at start (a new pairing restarts the app, [relaunch]). */
    fun hub(): Hub = Hub(homeUrl, remoteUrl, prefs.getString(KEY, "").orEmpty(), prefs.getString(PIN, "").orEmpty()) {
        // The hub moved (a new remote_address): the same key works there; used from the next start.
        prefs.edit().putString(REMOTE, it).apply()
    }

    /**
     * Joins the hub at [address] (as typed: "homeassistant.local", "192.168.1.20:8765", a name from the internet)
     * with its [installCode], as [deviceId] (its diagnostics id) named [deviceName]: the hub gives it a key of its own,
     * so it can be blocked or removed on the hub's page. Returns null when it worked, or what went wrong, in words.
     */
    suspend fun pair(
        http: OkHttpClient,
        address: String,
        installCode: String,
        deviceId: String,
        deviceName: String,
    ): String? = withContext(Dispatchers.IO) {
        val base = baseUrl(address) ?: return@withContext "That isn't an address."
        val code = installCode.trim().lowercase()
        if (code.isEmpty()) return@withContext "Type the hub's install code."
        val quick = http.newBuilder().callTimeout(PAIR_TIMEOUT_S, TimeUnit.SECONDS).build()
        try {
            val url = "$base/pair/$code".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("id", deviceId)?.addQueryParameter("name", deviceName)?.build()
                ?: return@withContext "That isn't an address."
            quick.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (response.code == NOT_FOUND) return@withContext "The hub doesn't know that install code."
                if (!response.isSuccessful) return@withContext "The hub answered ${response.code}."
                val answer = Json.parseToJsonElement(response.body.string()).jsonObject
                val remote = answer["remoteUrl"]?.jsonPrimitive?.content.orEmpty()
                // Typed the internet address: there's no home address to try first.
                val sameAsRemote = remote.toHttpUrlOrNull()?.host == base.toHttpUrlOrNull()?.host
                save(
                    if (sameAsRemote) "" else base,
                    remote,
                    answer.getValue("key").jsonPrimitive.content,
                    answer.getValue("pin").jsonPrimitive.content,
                )
                EventLog.event("hub_paired", "remote" to remote.isNotEmpty())
                null
            }
        } catch (e: IOException) {
            EventLog.error("hub_pair_failed", e)
            "Couldn't reach a hub there."
        } catch (e: IllegalArgumentException) {
            EventLog.error("hub_pair_failed", e)
            "That isn't a Media Hub."
        } catch (e: NoSuchElementException) {
            EventLog.error("hub_pair_failed", e)
            "That isn't a Media Hub."
        }
    }

    /**
     * Pairs by itself at home, without the install code, while the hub's home pairing window is open (server/src/access.rs,
     * /pair/home): an app that knows the hub's home address asks once per start, in the background, key or not (a key
     * from an earlier hub install may be one the hub no longer knows; pairing again by device id replaces it). A box just
     * woken may have no network yet, so a failed connection is tried again for about two minutes. The key is used from
     * the next start. Closed window: a 404, quietly.
     */
    fun pairAtHome(http: OkHttpClient, deviceId: String, deviceName: String) {
        val home = homeUrl
        if (home.isEmpty()) return
        val url = "$home/pair/home".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("id", deviceId)?.addQueryParameter("name", deviceName)?.build() ?: return
        thread(name = "hub-pair-at-home", isDaemon = true) {
            val quick = http.newBuilder().callTimeout(PAIR_TIMEOUT_S, TimeUnit.SECONDS).build()
            repeat(PAIR_HOME_TRIES) { attempt ->
                try {
                    quick.newCall(Request.Builder().url(url).build()).execute().use { response ->
                        if (!response.isSuccessful) return@thread
                        val answer = Json.parseToJsonElement(response.body.string()).jsonObject
                        val remote = answer["remoteUrl"]?.jsonPrimitive?.content.orEmpty()
                        save(
                            home,
                            remote,
                            answer.getValue("key").jsonPrimitive.content,
                            answer.getValue("pin").jsonPrimitive.content,
                        )
                        EventLog.event("hub_paired", "remote" to remote.isNotEmpty(), "at_home" to true)
                    }
                    return@thread
                } catch (_: IOException) {
                    // no network yet, away from home, or the hub is down
                    if (attempt < PAIR_HOME_TRIES - 1) Thread.sleep(PAIR_HOME_WAIT_MS)
                } catch (e: IllegalArgumentException) {
                    EventLog.error("hub_pair_failed", e)
                    return@thread
                } catch (e: NoSuchElementException) {
                    EventLog.error("hub_pair_failed", e)
                    return@thread
                }
            }
        }
    }

    /** Stops using a hub. */
    fun forget() = save("", "", "", "")

    // commit, not apply: the app restarts right after pairing (relaunch), which would lose a write still in the background.
    private fun save(home: String, remote: String, key: String, pin: String) {
        prefs.edit().putString(HOME, home).putString(REMOTE, remote).putString(KEY, key).putString(PIN, pin).commit()
    }

    companion object {
        private const val HOME = "homeUrl"
        private const val REMOTE = "remoteUrl"
        private const val KEY = "key"
        private const val PIN = "pin"
        private const val PORT = 8765
        private const val PAIR_HOME_TRIES = 8
        private const val PAIR_HOME_WAIT_MS = 15_000L
        private const val PAIR_TIMEOUT_S = 10L
        private const val NOT_FOUND = 404

        /** "homeassistant.local" -> "http://homeassistant.local:8765"; null if it isn't an address. */
        fun baseUrl(address: String): String? {
            var a = address.trim().trimEnd('/')
            if (a.isEmpty()) return null
            if (!a.contains("://")) a = "http://$a"
            val url = a.toHttpUrlOrNull() ?: return null
            val port = if (Regex(":\\d+$").containsMatchIn(a.substringAfter("://"))) url.port else PORT
            return "http://${url.host}:$port"
        }

        /** Starts the app again, so everything is built with the hub now saved. */
        fun relaunch(context: Context) {
            val start = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?: context.packageManager.getLeanbackLaunchIntentForPackage(context.packageName)
            if (start != null) {
                start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                context.startActivity(start)
            }
            exitProcess(0)
        }
    }
}
