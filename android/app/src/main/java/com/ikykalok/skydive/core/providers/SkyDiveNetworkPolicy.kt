package com.ikykalok.skydive.core.providers

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress

/**
 * Enforces HTTPS-only for all public domains while allowing cleartext HTTP
 * strictly for loopback and RFC1918 LAN addresses (e.g. a user's PC running
 * FreeLLMAPI at http://192.168.1.42:31415/v1 or Ollama at :11434).
 */
class SkyDiveNetworkPolicy : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        if (!req.url.isHttps && !isLocalOrLan(req.url)) {
            throw IOException(
                "Blocked insecure http:// request to public host ${req.url.host}. Use https:// for public endpoints."
            )
        }
        return chain.proceed(req)
    }

    companion object {
        fun isLocalOrLan(url: HttpUrl): Boolean = isLocalOrLanHost(url.host)

        fun isLocalOrLanHost(rawHost: String): Boolean {
            val host = rawHost.trim().trimStart('[').trimEnd(']').lowercase().trimEnd('.')
            if (host.isEmpty()) return false
            if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "10.0.2.2") return true
            if (host.endsWith(".local")) return true

            val ipMatch = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""").matchEntire(host)
            if (ipMatch != null) {
                val (a, b, c, d) = ipMatch.destructured.toList().map { it.toIntOrNull() ?: return false }
                if (a > 255 || b > 255 || c > 255 || d > 255) return false
                return when {
                    a == 127 -> true // loopback
                    a == 10 -> true // RFC1918 10.0.0.0/8
                    a == 172 && b in 16..31 -> true // RFC1918 172.16.0.0/12
                    a == 192 && b == 168 -> true // RFC1918 192.168.0.0/16
                    a == 169 && b == 254 -> true // link-local 169.254.0.0/16
                    else -> false
                }
            }

            return runCatching {
                val addr = InetAddress.getByName(host)
                addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress
            }.getOrDefault(false)
        }
    }
}
