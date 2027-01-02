package app.hub

import android.os.SystemClock
import android.util.Base64
import app.hub.diagnostics.EventLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * The Media Hub on the Pi (server/), shared by the TV and Music apps, reached two ways:
 *
 * - Its internet address ([remoteUrl]: a name and the port the home router forwards to the hub), with
 *   the hub key on every request. Since Nov 14 that's an HTTPS port with a real certificate, which the
 *   home's DNS points at the hub at home, so it's used at home too. Older pairings trust the hub's own
 *   certificate by its fingerprint ([certPin]).
 * - The home address it paired on ([homeUrl], port 8765 on the home network), when the internet
 *   address doesn't answer.
 *
 * Which one is worked out as needed ([url]) from the hub's /health, which says whether the request came
 * from home and, to home requests, the hub's internet address now: a new one is handed to [onRemote]
 * (saved, used from the next start), so a paired app follows the hub to a new address by itself.
 */
class Hub(
    private val homeUrl: String,
    private val remoteUrl: String,
    private val key: String,
    certPin: String,
    private val onRemote: (String) -> Unit = {},
) {
    val enabled: Boolean get() = homeUrl.isNotEmpty() || remoteUrl.isNotEmpty()

    /** The address the key goes to, for what's only given to a known device; empty if it paired without one. */
    val secureUrl: String get() = remoteUrl.takeIf { it.startsWith("https://") }.orEmpty()

    private val remoteHost = remoteUrl.toHttpUrlOrNull()?.host
    private val pin: ByteArray? = certPin.removePrefix(
        "sha256/",
    ).takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.DEFAULT) }

    private val locating = Mutex()

    @Volatile private var chosen: String? = null

    @Volatile private var chosenAt = 0L

    /**
     * The hub's address for this device right now, rechecked every [RECHECK_MS]: a phone moves
     * between home and away often, and the home network can be down for a moment when it's checked.
     */
    suspend fun url(http: OkHttpClient): String = locating.withLock {
        chosen?.takeIf { SystemClock.elapsedRealtime() - chosenAt < RECHECK_MS }?.let { return it }
        val remote = if (remoteUrl.isNotEmpty()) probe(http, remoteUrl) else null
        val (url, isAway) = when {
            remote?.where == HOME -> remoteUrl to false

            homeUrl.isNotEmpty() && probe(http, homeUrl) != null -> homeUrl to false

            // A hub from before Nov 14 doesn't say where: answering only over the internet means away.
            remote != null -> remoteUrl to (remote.where != HOME)

            remoteUrl.isNotEmpty() -> remoteUrl to true

            else -> homeUrl to false
        }
        if (url != chosen || isAway != away) {
            EventLog.event("hub_route", "via" to if (url == remoteUrl) "internet" else "home", "away" to isAway)
        }
        chosen = url
        away = isAway
        chosenAt = SystemClock.elapsedRealtime()
        url
    }

    /** After a request to the hub fails: the next one works out the route again (the device may have left home). */

    /** True when the hub is being reached over the internet (the last [url] chose the away route). */
    @Volatile var away = false
        private set

    fun forget() {
        chosen = null
    }

    /** What the hub's /health at [base] said: null if it didn't answer as the hub. */
    private class Health(val where: String?)

    private suspend fun probe(http: OkHttpClient, base: String): Health? = withContext(Dispatchers.IO) {
        val quick = http.newBuilder().callTimeout(HOME_CHECK_MS, TimeUnit.MILLISECONDS).build()
        runCatching {
            quick.newCall(Request.Builder().url("$base/health").build()).execute().use { response ->
                if (!response.isSuccessful || response.body.string().trim() != "ok") return@use null
                newRemote(response.header("X-Hub-Remote"))?.let { onRemote(it) }
                Health(response.header("X-Hub-Where"))
            }
        }.getOrNull()
    }

    @Volatile private var reportedRemote: String? = null

    /** The hub's internet address as it says now, if it's a different one from the saved one (once). */
    private fun newRemote(said: String?): String? {
        val url = said?.trim()?.trimEnd('/')?.takeIf { it.startsWith("https://") && it.toHttpUrlOrNull() != null }
        if (url == null || url == remoteUrl.trimEnd('/') || url == reportedRemote) return null
        reportedRemote = url
        EventLog.event("hub_remote_changed")
        return url
    }

    /**
     * Sets up the app's HTTP client for the hub's internet address: the key on its requests (and
     * nobody else's), and its own certificate trusted. Every other site is checked as usual.
     */
    fun configure(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        val host = remoteHost ?: return builder
        // On each request as it goes out, not the call as a whole: a redirect elsewhere must not carry the key.
        builder.addNetworkInterceptor { chain ->
            val request = chain.request()
            chain.proceed(
                if (request.url.isHttps && request.url.host == host) {
                    request.newBuilder().header(
                        KEY_HEADER,
                        key,
                    ).build()
                } else {
                    request
                },
            )
        }
        // A real certificate (Nov 14 on) needs nothing more; the hub's own one is trusted by its fingerprint.
        val pin = pin ?: return builder
        val system = systemTrust()
        val trust = object : X509TrustManager {
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (!isHub(chain.firstOrNull(), pin)) system.checkServerTrusted(chain, authType)
            }
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                system.checkClientTrusted(
                    chain,
                    authType,
                )
            override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val usual = HttpsURLConnection.getDefaultHostnameVerifier()
        // The hub's certificate names no address (the home's changes); it's known by its key instead.
        val names = HostnameVerifier { name, session ->
            (name == host && isHub(session.peerCertificates.firstOrNull(), pin)) || usual.verify(name, session)
        }
        return builder.sslSocketFactory(tls.socketFactory, trust).hostnameVerifier(names)
    }

    private fun isHub(cert: Certificate?, pin: ByteArray): Boolean =
        cert != null && MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded).contentEquals(pin)

    private fun systemTrust(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    private companion object {
        const val KEY_HEADER = "X-Hub-Key"
        const val HOME = "home"
        const val RECHECK_MS = 2 * 60_000L
        const val HOME_CHECK_MS = 1_500L
    }
}
