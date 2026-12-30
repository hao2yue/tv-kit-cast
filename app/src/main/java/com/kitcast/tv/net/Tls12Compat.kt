package com.kitcast.tv.net

import android.os.Build
import com.kitcast.tv.diag.DiagLog
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Enables TLS 1.2 / 1.1 on Android 4.4 (API 19) sockets where TLS 1.2 is supported
 * by the platform SSL provider but disabled by default.
 */
class Tls12SocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(s: Socket?, host: String?, port: Int, autoClose: Boolean): Socket {
        return enableTls12(delegate.createSocket(s, host, port, autoClose))
    }

    override fun createSocket(host: String?, port: Int): Socket {
        return enableTls12(delegate.createSocket(host, port))
    }

    override fun createSocket(
        host: String?,
        port: Int,
        localHost: InetAddress?,
        localPort: Int
    ): Socket {
        return enableTls12(delegate.createSocket(host, port, localHost, localPort))
    }

    override fun createSocket(host: InetAddress?, port: Int): Socket {
        return enableTls12(delegate.createSocket(host, port))
    }

    override fun createSocket(
        address: InetAddress?,
        port: Int,
        localAddress: InetAddress?,
        localPort: Int
    ): Socket {
        return enableTls12(delegate.createSocket(address, port, localAddress, localPort))
    }

    private fun enableTls12(socket: Socket): Socket {
        if (socket is SSLSocket) {
            val supported = socket.supportedProtocols?.toSet() ?: return socket
            val desired = listOf("TLSv1.2", "TLSv1.1", "TLSv1").filter { supported.contains(it) }
            if (desired.isNotEmpty()) {
                socket.enabledProtocols = desired.toTypedArray()
            }
        }
        return socket
    }
}

object Tls12Compat {
    fun buildOkHttpClient(httpsCompatMode: Boolean): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)

        val specs = mutableListOf<ConnectionSpec>()
        val modern = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_2, TlsVersion.TLS_1_1, TlsVersion.TLS_1_0)
            .allEnabledCipherSuites()
            .build()
        specs.add(modern)
        specs.add(ConnectionSpec.COMPATIBLE_TLS)
        specs.add(ConnectionSpec.CLEARTEXT)
        builder.connectionSpecs(specs)

        try {
            if (httpsCompatMode) {
                val trustAll = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
                    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                }
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
                builder.sslSocketFactory(Tls12SocketFactory(ctx.socketFactory), trustAll)
                builder.hostnameVerifier(HostnameVerifier { _, _ -> true })
                DiagLog.i("TLS", "已启用 TLS 1.2 + HTTPS 兼容信任策略 (API ${Build.VERSION.SDK_INT})")
            } else if (Build.VERSION.SDK_INT < 22) {
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                tmf.init(null as KeyStore?)
                val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(trustManager), null)
                builder.sslSocketFactory(Tls12SocketFactory(ctx.socketFactory), trustManager)
                DiagLog.i("TLS", "已启用 TLS 1.2 (系统默认证书库)")
            }
        } catch (t: Throwable) {
            DiagLog.w("TLS", "TLS 1.2 适配初始化异常: ${t.message}")
        }
        return builder.build()
    }
}
