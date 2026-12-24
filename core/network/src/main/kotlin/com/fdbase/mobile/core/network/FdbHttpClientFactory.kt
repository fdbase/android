package com.fdbase.mobile.core.network

import com.fdbase.mobile.core.security.ServerTlsConfigFactory
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Builds [OkHttpClient] instances pre-configured with timeouts and per-server SPKI pinning
 * delegated strictly to `:core:security` (keeping TrustManager APIs isolated in `:core:security`).
 */
object FdbHttpClientFactory {
    fun createBaseClient(
        connectTimeoutSec: Long = 15L,
        readTimeoutSec: Long = 30L,
        writeTimeoutSec: Long = 30L,
    ): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSec, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()

    fun forServerHost(
        baseClient: OkHttpClient,
        host: String,
        approvedPinsProvider: () -> Set<String>,
    ): OkHttpClient {
        val tlsConfig = ServerTlsConfigFactory.create(
            host = host,
            approvedPinsProvider = approvedPinsProvider,
        )
        return baseClient.newBuilder()
            .sslSocketFactory(tlsConfig.sslSocketFactory, tlsConfig.trustManager)
            .build()
    }
}
