package com.kitcast.tv.player

import android.net.Uri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.upstream.BaseDataSource
import com.google.android.exoplayer2.upstream.DataSourceException
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.HttpDataSource
import com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException
import com.google.android.exoplayer2.upstream.HttpDataSource.RequestProperties
import com.kitcast.tv.diag.DiagLog
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.Collections

/**
 * Custom ExoPlayer 2.19 HttpDataSource backed by OkHttp 3.12.x LTS (API 19 compatible),
 * avoiding ExoPlayer's extension-okhttp which transitively requires OkHttp 4 (API 21+).
 */
class OkHttp3DataSource(
    private val callFactory: Call.Factory,
    private val userAgent: String,
    private val defaultRequestProperties: RequestProperties? = null
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

    class Factory(
        private val callFactory: Call.Factory,
        private val userAgent: String
    ) : HttpDataSource.Factory {
        private val defaultRequestProperties = RequestProperties()

        override fun createDataSource(): HttpDataSource {
            return OkHttp3DataSource(callFactory, userAgent, defaultRequestProperties)
        }

        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): HttpDataSource.Factory {
            this.defaultRequestProperties.clearAndSet(defaultRequestProperties)
            return this
        }
    }

    private val requestProperties = RequestProperties()
    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var responseByteStream: InputStream? = null
    private var opened = false
    private var bytesToRead: Long = 0L
    private var bytesRead: Long = 0L

    override fun getUri(): Uri? {
        return response?.request()?.url()?.let { Uri.parse(it.toString()) } ?: dataSpec?.uri
    }

    override fun getResponseCode(): Int {
        return response?.code() ?: -1
    }

    override fun getResponseHeaders(): Map<String, List<String>> {
        return response?.headers()?.toMultimap() ?: Collections.emptyMap()
    }

    override fun setRequestProperty(name: String, value: String) {
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        bytesRead = 0L
        bytesToRead = 0L
        transferInitializing(dataSpec)

        val request = buildRequest(dataSpec)
        val resp: Response
        try {
            resp = callFactory.newCall(request).execute()
            response = resp
            responseByteStream = resp.body()?.byteStream()
        } catch (e: IOException) {
            DiagLog.e("HTTP", "打开媒体流失败: ${dataSpec.uri}", e)
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        val responseCode = resp.code()
        if (!resp.isSuccessful) {
            val headers = resp.headers().toMultimap()
            val errorBody = try {
                resp.body()?.bytes() ?: ByteArray(0)
            } catch (e: IOException) {
                DiagLog.w("HTTP", "读取 HTTP $responseCode 错误响应体失败", e)
                ByteArray(0)
            }
            closeQuietly()
            throw InvalidResponseCodeException(
                responseCode,
                resp.message(),
                if (responseCode == 416) DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) else null,
                headers,
                dataSpec,
                errorBody
            )
        }

        val bytesToSkip = if (responseCode == 200 && dataSpec.position != 0L) dataSpec.position else 0L
        val contentLength = resp.body()?.contentLength() ?: -1L
        val availableBytes = if (contentLength != -1L) (contentLength - bytesToSkip).coerceAtLeast(0L) else -1L
        bytesToRead = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() && availableBytes != -1L ->
                minOf(dataSpec.length, availableBytes)
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            availableBytes != -1L -> availableBytes
            else -> C.LENGTH_UNSET.toLong()
        }

        opened = true
        transferStarted(dataSpec)

        if (bytesToSkip > 0L) {
            try {
                skipFully(bytesToSkip)
            } catch (e: IOException) {
                DiagLog.e("HTTP", "跳过响应字节失败 (bytesToSkip=$bytesToSkip)", e)
                closeQuietly()
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    dataSpec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
        }
        return bytesToRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val stream = responseByteStream ?: return C.RESULT_END_OF_INPUT
        if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
        }
        val toRead = if (bytesToRead == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesToRead - bytesRead).toInt()
        }
        return try {
            val read = stream.read(buffer, offset, toRead)
            if (read == -1) {
                if (bytesToRead != C.LENGTH_UNSET.toLong()) {
                    throw HttpDataSource.HttpDataSourceException(
                        dataSpec ?: return C.RESULT_END_OF_INPUT,
                        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                        HttpDataSource.HttpDataSourceException.TYPE_READ
                    )
                }
                C.RESULT_END_OF_INPUT
            } else {
                bytesRead += read
                bytesTransferred(read)
                read
            }
        } catch (e: IOException) {
            DiagLog.e("HTTP", "读取媒体流异常: ${dataSpec?.uri}", e)
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                checkNotNull(dataSpec),
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
    }

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
            closeQuietly()
        }
    }

    private fun buildRequest(dataSpec: DataSpec): Request {
        val urlStr = dataSpec.uri.toString()
        val httpUrl = HttpUrl.parse(urlStr)
            ?: HttpUrl.parse(urlStr.replace(" ", "%20"))
            ?: throw HttpDataSource.HttpDataSourceException(
                "Malformed URL: $urlStr",
                dataSpec,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )

        val builder = Request.Builder().url(httpUrl)
        val mergedHeaders = LinkedHashMap<String, String>()
        defaultRequestProperties?.snapshot?.let { mergedHeaders.putAll(it) }
        mergedHeaders.putAll(requestProperties.snapshot)
        mergedHeaders.putAll(dataSpec.httpRequestHeaders)

        var hasUserAgent = false
        for ((k, v) in mergedHeaders) {
            if (k.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
            builder.header(k, v)
        }
        if (!hasUserAgent && userAgent.isNotBlank()) {
            builder.header("User-Agent", userAgent)
        }

        if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            val range = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                "bytes=${dataSpec.position}-${dataSpec.position + dataSpec.length - 1}"
            } else {
                "bytes=${dataSpec.position}-"
            }
            builder.header("Range", range)
        }

        val method = dataSpec.httpMethodString
        val body: RequestBody? = when {
            dataSpec.httpBody != null -> RequestBody.create(MediaType.parse("application/octet-stream"), dataSpec.httpBody!!)
            method.equals("POST", ignoreCase = true) -> RequestBody.create(null, ByteArray(0))
            else -> null
        }
        builder.method(method, body)
        return builder.build()
    }

    private fun skipFully(bytesToSkip: Long) {
        val stream = responseByteStream ?: return
        var remaining = bytesToSkip
        val skipBuf = ByteArray(4096)
        while (remaining > 0L) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException()
            }
            val n = stream.read(skipBuf, 0, minOf(remaining, skipBuf.size.toLong()).toInt())
            if (n == -1) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            remaining -= n
            bytesTransferred(n)
        }
    }

    private fun closeQuietly() {
        try {
            responseByteStream?.close()
        } catch (t: Throwable) {
            DiagLog.w("HTTP", "关闭媒体流 InputStream 异常", t)
        }
        responseByteStream = null
        try {
            response?.close()
        } catch (t: Throwable) {
            DiagLog.w("HTTP", "关闭 OkHttp Response 异常", t)
        }
        response = null
    }
}
