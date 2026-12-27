package com.novatv.app.data.source

import android.util.Log
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.random.Random

/** Downloads of repo and extension files. GitHub sometimes answers "busy" (503): waiting a little is enough. */
object Download {
    private class BusyException(message: String) : Exception(message)

    fun once(client: OkHttpClient, url: String): ByteArray =
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (resp.code == 429 || resp.code >= 500) throw BusyException("HTTP ${resp.code}")
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            resp.body?.bytes() ?: error("empty file")
        }

    /** Tries up to [tries] times, waiting 1, 2, 4... seconds in between. A missing file (404) is not asked for again. */
    suspend fun patient(client: OkHttpClient, url: String, tries: Int = 6): ByteArray {
        var wait = 1_000L
        repeat(tries - 1) {
            val why = try { return once(client, url) } catch (e: BusyException) { e } catch (e: IOException) { e }
            Log.i("Download", "$url: ${why.message}, again in $wait ms")
            delay(wait + Random.nextLong(1_000))
            wait *= 2
        }
        return once(client, url)
    }
}
