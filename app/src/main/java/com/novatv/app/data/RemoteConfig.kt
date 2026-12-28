package com.novatv.app.data

import android.content.Context
import android.util.Log
import com.novatv.app.data.source.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * What the owner says to every user without a new version: remote/app.json in the app's repository.
 * When it cannot be read the app simply carries on.
 */
object RemoteConfig {
    private const val URL = "https://raw.githubusercontent.com/droubyyy-oss/nemostream/main/remote/app.json"

    data class Notice(val id: Int, val title: String, val message: String, val button: String, val url: String)
    data class Config(val maintenance: String?, val notice: Notice?, val whatsapp: String)

    fun parse(text: String): Config {
        val o = JSONObject(text)
        val m = o.optJSONObject("maintenance")
        val n = o.optJSONObject("notice")
        return Config(
            if (m?.optBoolean("on") == true) m.optString("message").ifBlank { "التطبيق تحت الصيانة حالياً، ارجع بعد شوي." } else null,
            n?.takeIf { it.optString("message").isNotBlank() }?.let {
                Notice(it.optInt("id"), it.optString("title").ifBlank { "رسالة من الجود+" }, it.optString("message"),
                    it.optString("button"), it.optString("url").takeIf { u -> u.startsWith("https://") }.orEmpty())
            },
            o.optString("whatsapp").filter(Char::isDigit)
        )
    }

    /** The address can be another one only in the emulator test. */
    suspend fun load(ctx: Context): Config? = withContext(Dispatchers.IO) {
        runCatching {
            val r = Http.getResponse(prefs(ctx).getString("url", URL) ?: URL)
            if (!r.isSuccessful) error("HTTP ${r.code}")
            parse(r.text)
        }.onSuccess { Log.i("Remote", "maintenance ${it.maintenance != null}, notice ${it.notice?.id}") }
            .onFailure { Log.w("Remote", "not read: $it") }.getOrNull()
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("aljoud_remote", Context.MODE_PRIVATE)

    /** A message is shown once; a new id makes it a new message. */
    fun isNew(ctx: Context, n: Notice) = prefs(ctx).getInt("notice", 0) != n.id
    fun seen(ctx: Context, n: Notice) = prefs(ctx).edit().putInt("notice", n.id).apply()

    /** "Later" is remembered for that version only. */
    fun skippedUpdate(ctx: Context) = prefs(ctx).getString("skipped", "").orEmpty()
    fun skipUpdate(ctx: Context, version: String) = prefs(ctx).edit().putString("skipped", version).apply()
}
