package app.hub.image

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import okhttp3.OkHttpClient

/**
 * The image loader every app uses for covers, posters and logos: Coil over the app's own HTTP
 * client, the one [app.hub.Hub.configure] set up, so pictures from the hub load away from home too
 * (with the hub key and its certificate). [http] is asked for lazily: the app's client may be made
 * after the loader. Return it from the Application's SingletonImageLoader.Factory.
 */
object HubImageLoader {
    fun create(context: PlatformContext, http: () -> OkHttpClient, crossfade: Boolean = true): ImageLoader =
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { http() })) }
            .crossfade(crossfade)
            .build()
}
