package com.novatv.app.data

import android.content.Context
import com.novatv.app.BuildConfig
import com.novatv.app.data.source.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest

/** The versions published on the app's GitHub Releases page. */
object AppReleases {
    private const val API = "https://api.github.com/repos/droubyyy-oss/nemostream/releases?per_page=100"

    /** From here on every build has the same version code, so Android installs any of them over any other. */
    private const val FIRST_SWITCHABLE = "5.4"

    data class Release(
        val version: String,
        val date: String,
        val url: String,
        val size: Long,
        val sha256: String
    ) {
        val isInstalled get() = compare(version, BuildConfig.VERSION_NAME) == 0
        val isNewer get() = compare(version, BuildConfig.VERSION_NAME) > 0
        /** Android refuses to put these over the installed app. */
        val needsUninstall get() = !isNewer && !isInstalled && compare(version, FIRST_SWITCHABLE) < 0
    }

    /** Compares "5.10" and "5.9" as numbers. */
    fun compare(a: String, b: String): Int {
        fun parts(s: String) = s.trim().removePrefix("v").split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrNull(i) ?: 0).compareTo(y.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        return 0
    }

    /** Newest first. Fails with a message for the user. */
    suspend fun list(): List<Release> = withContext(Dispatchers.IO) {
        val res = Http.getResponse(API, headers = mapOf("Accept" to "application/vnd.github+json"))
        if (res.code == 403 || res.code == 429) error("GitHub مشغول الآن، جرّب بعد شوي")
        if (!res.isSuccessful) error("تعذر قراءة النسخ (رمز ${res.code})")
        val arr = JSONArray(res.text)
        (0 until arr.length()).mapNotNull { i ->
            val r = arr.getJSONObject(i)
            if (r.optBoolean("draft")) return@mapNotNull null
            val assets = r.optJSONArray("assets") ?: return@mapNotNull null
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk") }
                ?: return@mapNotNull null
            Release(
                r.optString("tag_name").removePrefix("v"), r.optString("published_at").take(10),
                apk.optString("browser_download_url"), apk.optLong("size"),
                apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:").orEmpty()
            )
        }.sortedWith { a, b -> compare(b.version, a.version) }
    }

    /** Downloads the APK and checks it is complete and unchanged. */
    suspend fun download(ctx: Context, r: Release, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "apk").apply { mkdirs() }
        val out = File(dir, "ALJOUD-Plus-v${r.version}.apk")
        dir.listFiles()?.filter { it != out }?.forEach { it.delete() }
        if (out.exists() && out.length() == r.size && r.sha256.isNotEmpty() && sha256(out) == r.sha256) return@withContext out
        Http.client.newCall(Request.Builder().url(r.url).build()).execute().use { resp ->
            if (!resp.isSuccessful) error("تعذر التنزيل (رمز ${resp.code})")
            val input = resp.body?.byteStream() ?: error("الملف فارغ")
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                var shown = -1
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    val pct = if (r.size > 0) (done * 100 / r.size).toInt() else 0
                    if (pct != shown) { shown = pct; withContext(Dispatchers.Main) { onProgress(pct) } }
                }
            }
        }
        if (r.size > 0 && out.length() != r.size || r.sha256.isNotEmpty() && sha256(out) != r.sha256) {
            out.delete()
            error("الملف نزل ناقص، جرّب مرة ثانية")
        }
        out
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(64 * 1024); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
