package com.lagradost.cloudstream4.network

import android.content.DesktopContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.app
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress

/**
 * The Android app's "DNS over HTTPS" setting. Many ISPs block streaming sites through DNS: the
 * site's name resolves to a block server that drops the connection mid-handshake ("Received
 * close_notify during handshake"). Resolving names through a DoH provider gets the real address.
 * Applies to everything that uses the shared client: extensions, downloads and the read-ahead.
 */
object DnsSettings {
    /** Same providers as Android (its ids, so a future settings import lines up). */
    enum class Provider(val id: Int, val label: String, val url: String?, val bootstrap: List<String>) {
        None(0, "Off (system DNS)", null, emptyList()),
        Cloudflare(2, "Cloudflare", "https://cloudflare-dns.com/dns-query", listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001")),
        Google(1, "Google", "https://dns.google/dns-query", listOf("8.8.4.4", "8.8.8.8")),
        AdGuard(4, "AdGuard", "https://dns-unfiltered.adguard.com/dns-query", listOf("94.140.14.140", "94.140.14.141", "2a10:50c0::1:ff", "2a10:50c0::2:ff")),
        DnsWatch(5, "DNS.Watch", "https://resolver2.dns.watch/dns-query", listOf("84.200.69.80", "84.200.70.40", "2001:1608:10:25::1c04:b12f", "2001:1608:10:25::9249:d69b")),
        Quad9(6, "Quad9", "https://dns.quad9.net/dns-query", listOf("9.9.9.9", "149.112.112.112")),
        DnsSb(7, "DNS.SB", "https://doh.dns.sb/dns-query", listOf("185.222.222.222", "45.11.45.11", "2a09::", "2a11::")),
        CanadianShield(8, "Canadian Shield", "https://private.canadianshield.cira.ca/dns-query", listOf("149.112.121.10", "149.112.122.10", "2620:10a:80bb::10", "2620:10a:80bc::10"));

        companion object { fun of(id: Int) = entries.firstOrNull { it.id == id } ?: None }
    }

    private val prefs by lazy { DesktopContext.getSharedPreferences("network", 0) }

    /** The client NiceHttp started with, before any DNS change. */
    private val original: OkHttpClient by lazy { app.baseClient }

    /** Cloudflare by default: on desktop there's no ISP-independent fallback otherwise. */
    var provider by mutableStateOf(Provider.Cloudflare)
        private set

    /** Reads the saved choice and applies it; call once at startup, before extensions run. */
    fun init() {
        original // capture before replacing
        provider = runCatching { Provider.of(prefs.getInt("dns_provider", Provider.Cloudflare.id)) }.getOrDefault(Provider.Cloudflare)
        apply(provider)
    }

    fun choose(p: Provider) {
        provider = p
        runCatching { prefs.edit().putInt("dns_provider", p.id).apply() }
        apply(p)
    }

    private fun apply(p: Provider) {
        app.baseClient = clientFor(original, p)
    }

    internal fun clientFor(base: OkHttpClient, p: Provider): OkHttpClient {
        val url = p.url ?: return base
        val doh = DnsOverHttps.Builder()
            .client(base)
            .url(url.toHttpUrl())
            .bootstrapDnsHosts(p.bootstrap.map { InetAddress.getByName(it) })
            .build()
        return base.newBuilder().dns(doh).build()
    }
}
