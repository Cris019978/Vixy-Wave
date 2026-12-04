package com.example.data.source.newpipe

import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OkHttp-backed [Downloader] bridge for TeamNewPipe NewPipeExtractor.
 * Shares Vixy's connection pool and Happy Eyeballs DNS/HTTP2 stack.
 */
class NewPipeOkHttpDownloader(
    baseClient: OkHttpClient
) : Downloader() {

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val method = request.httpMethod().uppercase()
        val dataToSend = request.dataToSend()
        val headersBuilder = Headers.Builder()
        var contentTypeHeader: String? = null
        var hasUserAgent = false

        request.headers().forEach { (key, values) ->
            if (key.equals("Content-Type", ignoreCase = true)) {
                contentTypeHeader = values.firstOrNull()
            }
            if (key.equals("User-Agent", ignoreCase = true)) {
                hasUserAgent = true
            }
            values.forEach { value ->
                headersBuilder.add(key, value)
            }
        }
        if (!hasUserAgent) {
            headersBuilder.add("User-Agent", DEFAULT_USER_AGENT)
        }

        val requestBody = when {
            dataToSend != null -> {
                val mediaType = (contentTypeHeader ?: "application/json; charset=utf-8").toMediaTypeOrNull()
                dataToSend.toRequestBody(mediaType)
            }
            method == "POST" || method == "PUT" || method == "PATCH" -> {
                ByteArray(0).toRequestBody(null)
            }
            else -> null
        }

        val okRequest = okhttp3.Request.Builder()
            .url(request.url())
            .headers(headersBuilder.build())
            .method(method, requestBody)
            .build()

        client.newCall(okRequest).execute().use { okResponse ->
            if (okResponse.code == 429) {
                throw ReCaptchaException("reCaptcha Challenge requested", request.url())
            }
            val bodyString = okResponse.body?.string().orEmpty()
            val latestUrl = okResponse.request.url.toString()
            return Response(
                okResponse.code,
                okResponse.message,
                okResponse.headers.toMultimap(),
                bodyString,
                latestUrl
            )
        }
    }

    companion object {
        private const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:136.0) Gecko/20100101 Firefox/136.0"

        @Volatile
        private var initialized = false
        private val initLock = Any()

        fun ensureInitialized(httpClient: OkHttpClient) {
            if (initialized) return
            synchronized(initLock) {
                if (initialized) return
                NewPipe.init(
                    NewPipeOkHttpDownloader(httpClient),
                    Localization("es", "ES"),
                    ContentCountry("US")
                )
                initialized = true
            }
        }
    }
}
