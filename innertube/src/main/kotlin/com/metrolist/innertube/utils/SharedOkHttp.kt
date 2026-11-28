package com.metrolist.innertube.utils

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * App-wide base OkHttp client. Clients derived with [OkHttpClient.newBuilder] share its
 * connection pool, dispatcher and TLS session state, so keep per-site settings (timeouts,
 * proxy, interceptors) on the derived builder and never on the base.
 */
object SharedOkHttp {
    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .build()
    }
}
