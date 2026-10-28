package net.jkraemer.photos.media

import net.jkraemer.photos.immich.ImmichConnection
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/** Authenticates requests to the Immich server and no other host, so the key never leaks to third parties. */
class ApiKeyInterceptor(private val connection: () -> ImmichConnection?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val serverHost = connection()?.let { it.serverUrl.toHttpUrlOrNull()?.host }
        if (serverHost == null || request.url.host != serverHost) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("x-api-key", connection()!!.apiKey).build())
    }
}
