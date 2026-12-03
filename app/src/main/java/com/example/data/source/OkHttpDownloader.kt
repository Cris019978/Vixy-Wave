package com.example.data.source

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Lightweight OkHttp adapter for NewPipeExtractor's [Downloader] SPI.
 * Enforces explicit timeouts, modern headers, and HTTP 429 rate-limit detection.
 */
class OkHttpDownloader(
    private val client: OkHttpClient = defaultClient()
) : Downloader() {

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val builder = okhttp3.Request.Builder()
            .url(url)
            .header("User-Agent", DEFAULT_USER_AGENT)
            .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")

        var hasCookie = false
        for ((key, values) in headers) {
            if (key.equals("Cookie", ignoreCase = true)) {
                hasCookie = true
            }
            builder.removeHeader(key)
            for (value in values) {
                builder.addHeader(key, value)
            }
        }
        if (!hasCookie && url.contains("youtube.com", ignoreCase = true)) {
            builder.header("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+678")
        }

        when (httpMethod.uppercase()) {
            "HEAD" -> builder.head()
            "POST" -> builder.post((dataToSend ?: ByteArray(0)).toRequestBody())
            "PUT" -> builder.put((dataToSend ?: ByteArray(0)).toRequestBody())
            "DELETE" -> builder.delete(dataToSend?.toRequestBody())
            else -> builder.get()
        }

        val call = client.newCall(builder.build())
        call.execute().use { okResponse ->
            if (okResponse.code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", url)
            }

            val bodyString = okResponse.body?.string().orEmpty()
            val responseHeaders = okResponse.headers.toMultimap()
            val finalUrl = okResponse.request.url.toString()

            return Response(
                okResponse.code,
                okResponse.message,
                responseHeaders,
                bodyString,
                finalUrl
            )
        }
    }

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
