package app.tv.source.xtream

import android.os.SystemClock
import app.hub.diagnostics.EventLog
import app.tv.settings.XtreamCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * HTTP calls to an Xtream Codes panel's player_api.php. Returns raw bodies; the Rust core reads
 * them (shared/core/src/xtream.rs).
 */
class XtreamApi(private val http: OkHttpClient, private val credentials: XtreamCredentials) {
    suspend fun authenticate(): XtreamAuthResponse = XtreamAuthResponse.parse(get(action = null))

    suspend fun liveCategories(): String = get("get_live_categories")

    suspend fun liveStreams(): String = get("get_live_streams")

    /**
     * The stream's full guide (get_simple_data_table). Not get_short_epg: this provider's stops about
     * 3 hours ahead whatever limit it's asked for.
     */
    suspend fun fullEpg(streamId: String): String = get("get_simple_data_table", "stream_id" to streamId)

    private suspend fun get(action: String?, vararg params: Pair<String, String>): String = withContext(
        Dispatchers.IO,
    ) {
        val base = credentials.serverUrl.toHttpUrlOrNull()
            ?: throw XtreamException(XtreamErrors.INVALID_ADDRESS)
        val url = base.newBuilder()
            .addPathSegment("player_api.php")
            .addQueryParameter("username", credentials.username)
            .addQueryParameter("password", credentials.password)
            .apply { if (action != null) addQueryParameter("action", action) }
            .apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
        try {
            val started = SystemClock.elapsedRealtime()
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw XtreamException("${XtreamErrors.forHttpStatus(response.code)} (HTTP ${response.code})")
                }
                response.body.string().also { body ->
                    // Size and time of the list downloads (not the many small guide requests).
                    if (action == null || action.startsWith("get_live")) {
                        EventLog.event(
                            "xtream_request",
                            "action" to (action ?: "login"),
                            "chars" to body.length,
                            "gzip" to (response.networkResponse?.header("Content-Encoding") == "gzip"),
                            "ms" to SystemClock.elapsedRealtime() - started,
                        )
                    }
                }
            }
        } catch (e: IOException) {
            throw XtreamException(XtreamErrors.forNetworkFailure(e), e)
        }
    }
}

/** Plain-language messages for a login that didn't work. The HTTP code or cause goes to the log alongside. */
object XtreamErrors {
    const val INVALID_ADDRESS = "That server address isn't valid. Check it for typos."
    const val LOGIN_REFUSED = "The provider didn't accept that username and password."
    const val NOT_A_PROVIDER = "That address answered, but not like an IPTV provider. Check the server address."
    const val BAD_LIST = "Logged in, but the provider sent a channel list this app can't read."

    /** The panel answered but said auth=0; its status says why when it bothers to. */
    fun forRefusedAccount(status: String?): String = when (status?.lowercase()) {
        "expired" -> "This provider account has expired."
        "banned", "disabled" -> "The provider has disabled this account."
        else -> LOGIN_REFUSED
    }

    fun forHttpStatus(code: Int): String = when (code) {
        401, 403 -> LOGIN_REFUSED

        // Some panels answer a wrong login with 404 as well as a wrong address, so name both.
        404 -> "Couldn't log in. Check the server address, then the username and password."

        in 500..599 -> "The provider's server is having problems. Try again in a few minutes."

        else -> "Couldn't log in. Check the server address, username and password."
    }

    fun forNetworkFailure(e: IOException): String = when (e) {
        is UnknownHostException -> "Couldn't find that server. Check the server address."

        is SSLException -> "Secure connection failed. Check whether the address should start with http:// or https://."

        is ConnectException, is SocketTimeoutException ->
            "Couldn't reach that server. Check the address and port, and the box's internet connection."

        else -> "Connection to the provider failed. Check the box's internet connection."
    }
}
