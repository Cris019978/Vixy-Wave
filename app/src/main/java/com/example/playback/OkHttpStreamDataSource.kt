package com.example.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.Call
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/**
 * Lightweight, pure-Kotlin Media3 [HttpDataSource] backed directly by [OkHttpClient].
 *
 * Benefits over [androidx.media3.datasource.DefaultHttpDataSource] (HttpURLConnection):
 * - Shares HTTP/2 connection pooling & TLS sessions with InnerTube stream probing.
 * - Uses OkHttp Happy Eyeballs (fast IPv6 -> IPv4 fallback) to eliminate carrier/Wi-Fi timeouts.
 * - Preserves custom per-request headers (e.g. ANDROID_VR / iOS User-Agent) cleanly across redirects.
 */
@OptIn(UnstableApi::class)
class OkHttpStreamDataSource(
    private val callFactory: Call.Factory,
    private val defaultUserAgent: String
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

    class Factory(
        private val callFactory: Call.Factory,
        private val defaultUserAgent: String
    ) : HttpDataSource.Factory {
        private val defaultRequestProperties = HttpDataSource.RequestProperties()

        override fun createDataSource(): HttpDataSource {
            return OkHttpStreamDataSource(callFactory, defaultUserAgent).apply {
                defaultRequestProperties.snapshot.forEach { (k, v) ->
                    setRequestProperty(k, v)
                }
            }
        }

        override fun setDefaultRequestProperties(defaultRequestProperties: MutableMap<String, String>): HttpDataSource.Factory {
            this.defaultRequestProperties.clearAndSet(defaultRequestProperties)
            return this
        }
    }

    private val requestProperties = HttpDataSource.RequestProperties()
    private var currentDataSpec: DataSpec? = null
    private var response: Response? = null
    private var responseByteStream: InputStream? = null
    private var opened = false
    private var bytesToRead = 0L
    private var bytesRead = 0L

    override fun setRequestProperty(name: String, value: String) {
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    override fun getResponseCode(): Int = response?.code ?: -1

    override fun getResponseHeaders(): Map<String, List<String>> {
        return response?.headers?.toMultimap() ?: emptyMap()
    }

    override fun getUri(): Uri? {
        return response?.request?.url?.toString()?.let(Uri::parse) ?: currentDataSpec?.uri
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun open(dataSpec: DataSpec): Long {
        currentDataSpec = dataSpec
        bytesRead = 0L
        bytesToRead = 0L
        transferInitializing(dataSpec)

        val request = buildOkHttpRequest(dataSpec)
        val executedResponse: Response = try {
            callFactory.newCall(request).execute()
        } catch (timeout: SocketTimeoutException) {
            throw HttpDataSource.HttpDataSourceException(
                timeout,
                dataSpec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        } catch (io: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                io,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        response = executedResponse
        val body: ResponseBody? = executedResponse.body
        responseByteStream = body?.byteStream()
        val responseCode = executedResponse.code

        if (!executedResponse.isSuccessful) {
            val headers = executedResponse.headers.toMultimap()
            val errorBodyBytes = runCatching { body?.bytes() }.getOrElse { ByteArray(0) } ?: ByteArray(0)
            closeConnectionQuietly()

            if (responseCode == 416 && dataSpec.position == 0L) {
                throw HttpDataSource.InvalidResponseCodeException(
                    responseCode,
                    executedResponse.message,
                    null,
                    headers,
                    dataSpec,
                    errorBodyBytes
                )
            }
            throw HttpDataSource.InvalidResponseCodeException(
                responseCode,
                executedResponse.message,
                null,
                headers,
                dataSpec,
                errorBodyBytes
            )
        }

        val contentLength = resolveContentLength(executedResponse, body, dataSpec)
        bytesToRead = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            contentLength != C.LENGTH_UNSET.toLong() -> contentLength
            else -> C.LENGTH_UNSET.toLong()
        }

        opened = true
        transferStarted(dataSpec)
        return bytesToRead
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        return try {
            val stream = responseByteStream ?: return C.RESULT_END_OF_INPUT
            val bytesToAttempt = if (bytesToRead == C.LENGTH_UNSET.toLong()) {
                length
            } else {
                val remaining = bytesToRead - bytesRead
                if (remaining <= 0L) return C.RESULT_END_OF_INPUT
                minOf(length.toLong(), remaining).toInt()
            }
            val readCount = stream.read(buffer, offset, bytesToAttempt)
            if (readCount == -1) {
                C.RESULT_END_OF_INPUT
            } else {
                bytesRead += readCount
                bytesTransferred(readCount)
                readCount
            }
        } catch (io: InterruptedIOException) {
            val spec = currentDataSpec ?: DataSpec(Uri.EMPTY)
            throw HttpDataSource.HttpDataSourceException(
                io,
                spec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        } catch (io: IOException) {
            val spec = currentDataSpec ?: DataSpec(Uri.EMPTY)
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                io,
                spec,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
    }

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
        }
        closeConnectionQuietly()
        currentDataSpec = null
    }

    private fun buildOkHttpRequest(dataSpec: DataSpec): Request {
        val headersBuilder = Headers.Builder()
        var hasUserAgent = false

        requestProperties.snapshot.forEach { (key, value) ->
            if (key.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
            headersBuilder.set(key, value)
        }
        dataSpec.httpRequestHeaders.forEach { (key, value) ->
            if (key.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
            headersBuilder.set(key, value)
        }
        if (!hasUserAgent) {
            headersBuilder.set("User-Agent", defaultUserAgent)
        }

        val rangeHeader = buildRangeHeader(dataSpec.position, dataSpec.length)
        if (rangeHeader != null) {
            headersBuilder.set("Range", rangeHeader)
        }
        if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
            headersBuilder.set("Accept-Encoding", "identity")
        }

        val builder = Request.Builder()
            .url(dataSpec.uri.toString())
            .headers(headersBuilder.build())

        when (dataSpec.httpMethod) {
            DataSpec.HTTP_METHOD_HEAD -> builder.head()
            else -> builder.get()
        }
        return builder.build()
    }

    private fun buildRangeHeader(position: Long, length: Long): String? {
        if (position == 0L && length == C.LENGTH_UNSET.toLong()) return null
        val start = position.coerceAtLeast(0L)
        return if (length != C.LENGTH_UNSET.toLong()) {
            "bytes=$start-${start + length - 1}"
        } else {
            "bytes=$start-"
        }
    }

    private fun resolveContentLength(
        resp: Response,
        body: ResponseBody?,
        dataSpec: DataSpec
    ): Long {
        val bodyLength = body?.contentLength() ?: -1L
        if (bodyLength >= 0L) return bodyLength
        val contentRange = resp.header("Content-Range") ?: return C.LENGTH_UNSET.toLong()
        val match = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)").find(contentRange)
        if (match != null) {
            val start = match.groupValues[1].toLongOrNull() ?: return C.LENGTH_UNSET.toLong()
            val end = match.groupValues[2].toLongOrNull() ?: return C.LENGTH_UNSET.toLong()
            return (end - start + 1L).coerceAtLeast(0L)
        }
        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else C.LENGTH_UNSET.toLong()
    }

    private fun closeConnectionQuietly() {
        runCatching { responseByteStream?.close() }
        runCatching { response?.close() }
        responseByteStream = null
        response = null
    }
}
