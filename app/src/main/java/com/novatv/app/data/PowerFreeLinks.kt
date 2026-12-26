package com.novatv.app.data

import android.content.Context
import org.json.JSONArray

/**
 * روابط قائمة «المحتوى المجاني الكامل».
 *
 * [LINKS] مفعّلة تلقائيًا لكل من يثبّت التطبيق: مصادر محتواها مرخّص أو ملكية عامة فقط.
 * أي رابط آخر يضيفه المستخدم بنفسه من: الإعدادات ← المستودعات والإضافات.
 *
 * الأنواع المقبولة: repo.json (إضافات CloudStream)، وcatalog.json، وM3U.
 */
object PowerFreeLinks {
    /** نسخة من هذا الكتالوج موجودة داخل التطبيق (assets/power_free.zip)، فيعمل حتى لو حُذف المستودع. */
    const val CLOUD = "https://raw.githubusercontent.com/droubyyy-oss/Cloud/catalog/"

    val LINKS = listOf(
        CLOUD + "catalog.json", // Internet Archive
        // CloudStream's own extensions: YouTube, Twitch, Dailymotion, Internet Archive, Invidious
        "https://raw.githubusercontent.com/recloudstream/extensions/master/repo.json",
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("aljoud_power_links", Context.MODE_PRIVATE)

    /** الروابط التي أضافها المستخدم من داخل التطبيق. */
    fun added(ctx: Context): List<String> = runCatching {
        val arr = JSONArray(prefs(ctx).getString("links", "[]"))
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    private fun store(ctx: Context, links: List<String>) =
        prefs(ctx).edit().putString("links", JSONArray(links).toString()).apply()

    fun add(ctx: Context, link: String) = store(ctx, (added(ctx) + link).distinct())

    fun remove(ctx: Context, link: String) {
        store(ctx, added(ctx) - link)
        setEnabled(ctx, link, true) // لو أضيف من جديد يكون مفعّلًا
    }

    fun all(ctx: Context): List<String> =
        (LINKS + added(ctx)).map { it.trim() }.filter { it.startsWith("http") }.distinct()

    /** كل الروابط مفعّلة إلا التي عطّلها المستخدم. */
    fun isEnabled(ctx: Context, link: String): Boolean = !prefs(ctx).getBoolean("off:$link", false)

    fun setEnabled(ctx: Context, link: String, on: Boolean) {
        prefs(ctx).edit().apply { if (on) remove("off:$link") else putBoolean("off:$link", true) }.apply()
    }

    fun enabled(ctx: Context): List<String> = all(ctx).filter { isEnabled(ctx, it) }
}
