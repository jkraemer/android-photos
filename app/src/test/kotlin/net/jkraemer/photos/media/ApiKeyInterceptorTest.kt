package net.jkraemer.photos.media

import net.jkraemer.photos.immich.ImmichConnection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApiKeyInterceptorTest {
    private val connection = ImmichConnection("https://immich.areca.cx", "secret-key")

    private fun keySentTo(url: String, stored: ImmichConnection?): String? {
        var sent: Request? = null
        val chain = object : Interceptor.Chain {
            val request = Request.Builder().url(url).build()
            override fun request() = request
            override fun proceed(request: Request): Response {
                sent = request
                return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
            }
            override fun call() = throw UnsupportedOperationException()
            override fun connection() = null
            override fun connectTimeoutMillis() = 0
            override fun withConnectTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
            override fun readTimeoutMillis() = 0
            override fun withReadTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
            override fun writeTimeoutMillis() = 0
            override fun withWriteTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
        }
        ApiKeyInterceptor { stored }.intercept(chain)
        return sent!!.header("x-api-key")
    }

    @Test fun keyOnlyForServerHost() {
        assertEquals("secret-key", keySentTo("https://immich.areca.cx/api/albums", connection))
        assertNull(keySentTo("https://example.org/image.jpg", connection))
        assertNull(keySentTo("https://immich.areca.cx/api/albums", null))
    }
}
