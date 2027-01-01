package com.lagradost.cloudstream4.network

import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import kotlin.test.Test
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DnsSettingsTest {
    private val base = OkHttpClient()

    @Test
    fun offKeepsTheSystemResolver() {
        assertSame(base, DnsSettings.clientFor(base, DnsSettings.Provider.None))
    }

    /** Needs the network; skipped quietly when offline. */
    @Test
    fun cloudflareResolvesThroughDoh() {
        val client = DnsSettings.clientFor(base, DnsSettings.Provider.Cloudflare)
        assertTrue(client.dns is DnsOverHttps)
        val ips = runCatching { client.dns.lookup("example.com") }.getOrNull() ?: return
        assertTrue(ips.isNotEmpty())
    }
}
