package com.lagradost.cloudstream3.network

import okhttp3.Headers
import okhttp3.Headers.Companion.toHeaders
import okhttp3.Interceptor
import okhttp3.Response
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * The Android app's Cloudflare interceptor, as extensions use it. On Android it solves a
 * Cloudflare challenge in a hidden WebView and keeps the cookies; the desktop app has no WebView
 * yet, so this passes requests through unchanged, sending any cookies already saved for the host.
 * Sites that need the challenge solved keep failing, but the extension loads and its other
 * sites work.
 */
class CloudflareKiller : Interceptor {
    /** Cookies by host, like Android's. */
    val savedCookies: MutableMap<String, Map<String, String>> = ConcurrentHashMap()

    fun getCookieHeaders(url: String): Headers {
        val host = runCatching { URI(url).host }.getOrNull() ?: return Headers.headersOf()
        val cookies = savedCookies[host] ?: return Headers.headersOf()
        return mapOf("Cookie" to cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }).toHeaders()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val cookies = savedCookies[request.url.host]
        if (cookies.isNullOrEmpty() || request.header("Cookie") != null) return chain.proceed(request)
        return chain.proceed(
            request.newBuilder().header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }).build()
        )
    }
}
