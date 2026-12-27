package com.lagradost.cloudstream3.network

import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.Response

/*
 * Many extensions create these when they start, even when their site needs neither, and could not
 * start without them. Here they pass requests on as they are: nothing gets around a site's bot
 * protection, so a site that uses it simply does not answer.
 */
class CloudflareKiller : Interceptor {
    val savedCookies: MutableMap<String, Map<String, String>> = mutableMapOf()
    fun getCookieHeaders(url: String): Headers = Headers.headersOf()
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request()).also { note(it) }

    companion object {
        private val guarded: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

        /** Only remembered, so the app can say why an extension shows nothing. */
        internal fun note(r: Response) {
            if (r.header("cf-mitigated") == "challenge") guarded.add(r.request.url.host.removePrefix("www."))
            else if (r.isSuccessful && guarded.isNotEmpty()) guarded.remove(r.request.url.host.removePrefix("www."))
        }

        internal fun isGuarded(url: String) = guarded.isNotEmpty() &&
            url.substringAfter("://").substringBefore('/').removePrefix("www.") in guarded


        const val TAG = "CloudflareKiller"
        fun parseCookieMap(cookie: String): Map<String, String> = cookie.split(";").mapNotNull {
            val (name, value) = it.split("=", limit = 2).takeIf { p -> p.size == 2 } ?: return@mapNotNull null
            if (name.isBlank() || value.isBlank()) null else name.trim() to value.trim()
        }.toMap()
    }
}

class DdosGuardKiller(private val alwaysBypass: Boolean) : Interceptor {
    val savedCookiesMap = mutableMapOf<String, Map<String, String>>()
    override fun intercept(chain: Interceptor.Chain): Response = chain.proceed(chain.request())
}
