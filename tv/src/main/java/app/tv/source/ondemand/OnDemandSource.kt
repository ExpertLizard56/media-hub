package app.tv.source.ondemand

import app.hub.Hub
import app.tv.model.CatalogRow
import app.tv.model.OnDemandAccess
import app.tv.model.OnDemandRefused
import app.tv.model.Title
import app.tv.model.TitleDetails
import app.tv.model.Version
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * On Demand's movies and shows, from the Media Hub (its /ondemand/ pages): the hub has the catalog,
 * and passes on what can be played only to devices its owner has allowed. Always asked at its secure
 * address, at home too: that's the one this device's key goes to. Every call throws an IOException
 * with a message to show, [OnDemandRefused] when there's no hub or it doesn't let this device in.
 */
class OnDemandSource(http: OkHttpClient, private val hub: Hub) {
    private val quick = http.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    /** Looking for versions can mean the hub searching elsewhere first. */
    private val patient = quick.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()

    suspend fun rows(): List<CatalogRow> = try {
        OnDemandParser.rows(get(quick, "rows"))
    } catch (e: NotThere) {
        throw OnDemandRefused(OnDemandAccess.NOT_SET_UP, e)
    }

    /** The row's titles after the first [skip], and whether there are more. */
    suspend fun titles(row: CatalogRow, skip: Int): Pair<List<Title>, Boolean> =
        OnDemandParser.titles(get(quick, "row", row.key) { addQueryParameter("skip", "$skip") })

    suspend fun search(words: String): List<Title> =
        OnDemandParser.titles(get(quick, "search") { addQueryParameter("q", words) }).first

    suspend fun details(id: String): TitleDetails = OnDemandParser.details(get(quick, "title", id))

    /** What [videoId] (a movie's id, an episode's) can be played from, best first. */
    suspend fun versions(videoId: String): List<Version> {
        val base = base()
        return OnDemandParser.versions(get(patient, "versions", videoId)) { path -> base.resolve(path)?.toString() }
    }

    /** Tells the hub that the version at [url] (one of [versions]') is on the screen. */
    suspend fun played(url: String) {
        val version = url.toHttpUrlOrNull() ?: return
        val address = version.newBuilder().setPathSegment(version.pathSize - 2, "played").build()
        val request = Request.Builder().url(address).post(ByteArray(0).toRequestBody()).build()
        withContext(Dispatchers.IO) {
            quick.newCall(request).execute().use {
                if (!it.isSuccessful) throw IOException("The Media Hub answered with an error (${it.code})")
            }
        }
    }

    private fun base(): HttpUrl = hub.secureUrl.toHttpUrlOrNull()
        ?: throw OnDemandRefused(OnDemandAccess.NO_HUB)

    private suspend fun get(client: OkHttpClient, vararg path: String, query: HttpUrl.Builder.() -> Unit = {}): String {
        val url = base().newBuilder().addPathSegment("ondemand")
        path.forEach(url::addPathSegment)
        val request = Request.Builder().url(url.apply(query).build()).build()
        return withContext(Dispatchers.IO) {
            val response = try {
                client.newCall(request).execute()
            } catch (e: IOException) {
                throw IOException("Couldn't reach the Media Hub", e)
            }
            response.use {
                val body = it.body.string()
                if (it.isSuccessful) return@use body
                // The hub says what went wrong in a line of its own.
                val said = body.trim().takeIf { text -> text.isNotEmpty() && text.length < LONGEST_MESSAGE && '<' !in text }
                    ?: "The Media Hub answered with an error (${it.code})"
                throw when (it.code) {
                    403 -> OnDemandRefused(OnDemandAccess.NOT_ALLOWED)
                    404 -> NotThere(said)
                    else -> IOException(said)
                }
            }
        }
    }

    private class NotThere(message: String) : IOException(message)

    private companion object {
        const val LONGEST_MESSAGE = 200
    }
}
