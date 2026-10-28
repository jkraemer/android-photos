package net.jkraemer.photos.media

import net.jkraemer.photos.immich.ImmichConnection
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Authenticates requests to the Immich server and no other host, so the key never leaks to third parties.
 * A request that already carries a key keeps it: a connection being checked brings its own.
 */
class ApiKeyInterceptor(private val connection: () -> ImmichConnection?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val stored = connection()
        val serverHost = stored?.serverUrl?.toHttpUrlOrNull()?.host
        if (stored == null || request.url.host != serverHost || request.header("x-api-key") != null) {
            return chain.proceed(request)
        }
        return chain.proceed(request.newBuilder().header("x-api-key", stored.apiKey).build())
    }
}
