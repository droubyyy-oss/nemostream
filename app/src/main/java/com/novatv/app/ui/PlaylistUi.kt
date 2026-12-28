package com.novatv.app.ui

import android.app.Activity
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.lifecycle.LifecycleCoroutineScope
import com.novatv.app.R
import com.novatv.app.data.Playlist
import com.novatv.app.data.PlaylistRepo
import com.novatv.app.data.PowerFreeLinks
import com.novatv.app.data.source.Cs3Extensions
import com.novatv.app.data.source.LiveTvProvider
import com.novatv.app.data.source.PowerFreeProvider
import com.novatv.app.data.source.Repo
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Playlist and repo screens shared by Settings and the home "تغيير القائمة" button. */
object PlaylistUi {
    private const val FREE = "المحتوى المجاني الكامل — أفلام ومسلسلات وقنوات تتحدث تلقائياً"

    private fun activeLabel(act: Activity): String =
        PlaylistRepo.active(act)?.name ?: "المحتوى المجاني الكامل"

    private fun label(p: Playlist) = "${p.name} — ${p.kind}"

    /** Call after the active playlist changed: drop cached content. */
    private fun changed(act: Activity, onChanged: () -> Unit) {
        Repo.clearCache()
        Repo.changedByUser = true
        LiveTvProvider.clearCache()
        onChanged()
    }

    /** Manage: switch the active playlist, add one, or delete one. */
    fun manager(act: Activity, scope: LifecycleCoroutineScope, onChanged: () -> Unit) {
        AjDialog.menu(
            act, "إدارة وتبديل قوائم التشغيل",
            listOf(
                "تبديل القائمة النشطة — الحالية: " + activeLabel(act),
                "إضافة قائمة تشغيل جديدة — Xtream Codes أو Stalker أو رابط M3U",
                "السيرفرات الاحتياطية — إذا وقع سيرفر اشتراكك بينتقل لغيره لحاله",
                "حذف قائمة — إزالة قائمة محفوظة"
            ),
            R.drawable.ic_playlist
        ) { which ->
            when (which) {
                0 -> switcher(act, onChanged)
                1 -> add(act, scope, onChanged)
                2 -> backups(act, onChanged)
                3 -> delete(act, onChanged)
            }
        }
    }

    fun switcher(act: Activity, onChanged: () -> Unit) {
        val lists = PlaylistRepo.all(act)
        val options = listOf(FREE) + lists.map { label(it) }
        val idx = PlaylistRepo.activeIndex(act)
        val checked = if (idx == PlaylistRepo.POWER_FREE_INDEX) 0 else idx + 1
        AjDialog.choose(act, "اختر القائمة", options, checked, R.drawable.ic_playlist) { which ->
            PlaylistRepo.setActive(act, if (which == 0) PlaylistRepo.POWER_FREE_INDEX else which - 1)
            Toast.makeText(act, "تم التبديل إلى: ${activeLabel(act)}", Toast.LENGTH_SHORT).show()
            changed(act, onChanged)
        }
    }

    /** Spare addresses of an Xtream subscription. */
    private fun backups(act: Activity, onChanged: () -> Unit) {
        val lists = PlaylistRepo.all(act).withIndex().filter { it.value.isXtream }
        if (lists.isEmpty()) {
            Toast.makeText(act, "السيرفرات الاحتياطية لاشتراكات Xtream فقط، وما عندك ولا واحد", Toast.LENGTH_LONG).show(); return
        }
        fun edit(idx: Int, p: Playlist) {
            val servers = field(act, "عناوين احتياطية، افصل بينها بفاصلة").apply { setText(p.backups.joinToString(", ")) }
            AjDialog.form(act, "السيرفرات الاحتياطية — ${p.name}", listOf(servers), "حفظ", R.drawable.ic_nav_dns) { h ->
                val all = PlaylistRepo.parseServers(servers.text.toString())
                PlaylistRepo.setBackups(act, idx, all)
                Toast.makeText(act, if (all.isEmpty()) "ما في سيرفرات احتياطية" else "تم الحفظ (${all.size})", Toast.LENGTH_SHORT).show()
                h.dismiss()
                changed(act, onChanged)
            }
        }
        if (lists.size == 1) { edit(lists[0].index, lists[0].value); return }
        AjDialog.menu(act, "لأي اشتراك؟", lists.map { it.value.name }, R.drawable.ic_playlist) { edit(lists[it].index, lists[it].value) }
    }

    private fun delete(act: Activity, onChanged: () -> Unit) {
        val lists = PlaylistRepo.all(act)
        if (lists.isEmpty()) {
            Toast.makeText(act, "لا توجد قوائم محفوظة", Toast.LENGTH_SHORT).show(); return
        }
        AjDialog.menu(act, "حذف قائمة", lists.map { label(it) }, R.drawable.ic_nav_trash) { which ->
            AjDialog.confirm(act, "حذف القائمة", "سيتم حذف \"${lists[which].name}\" من التطبيق. متأكد؟", "حذف", {
                PlaylistRepo.remove(act, which)
                changed(act, onChanged)
            }, R.drawable.ic_nav_trash)
        }
    }

    fun add(act: Activity, scope: LifecycleCoroutineScope, onChanged: () -> Unit) {
        AjDialog.menu(
            act, "إضافة قائمة تشغيل جديدة",
            listOf(
                "Xtream Codes API — اسم المستخدم وكلمة المرور وعنوان الخادم",
                "Stalker / MAG — عنوان البورتال وعنوان MAC",
                "رابط M3U — رابط قائمة القنوات",
                "كود التفعيل السريع — قريباً"
            ),
            R.drawable.ic_customize
        ) { which ->
            when (which) {
                0 -> addXtream(act, scope, onChanged)
                1 -> addStalker(act, scope, onChanged)
                2 -> addM3u(act, scope, onChanged)
                else -> Toast.makeText(act, "كود التفعيل السريع: قريباً", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun field(act: Activity, hint: String, password: Boolean = false) = EditText(act).apply {
        this.hint = hint
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        isSingleLine = true
        // Sideways, the keyboard would otherwise hide the whole form.
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_DONE
        setTextColor(0xFFFFFFFF.toInt())
        setHintTextColor(0xFF8892B0.toInt())
        textSize = 14f
        setBackgroundResource(R.drawable.bg_aj_pill)
        val pad = (14 * act.resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = (10 * act.resources.displayMetrics.density).toInt() }
    }

    private fun addXtream(act: Activity, scope: LifecycleCoroutineScope, onChanged: () -> Unit) {
        val name = field(act, "اسم القائمة (مثال: الجود A1)")
        val server = field(act, "عنوان الخادم (مثال: http://example.com:8080)")
        val user = field(act, "اسم المستخدم")
        val pass = field(act, "كلمة المرور", password = true)
        val spare = field(act, "سيرفرات احتياطية (اختياري)، افصل بينها بفاصلة")
        AjDialog.form(act, "Xtream Codes API", listOf(name, server, user, pass, spare), "تسجيل الدخول", R.drawable.ic_playlist) { h ->
            if (server.text.isBlank() || user.text.isBlank() || pass.text.isBlank()) {
                Toast.makeText(act, "عبّي الخادم واسم المستخدم وكلمة المرور", Toast.LENGTH_SHORT).show()
                return@form
            }
            h.primary.isEnabled = false
            h.primary.text = "جاري التحقق..."
            scope.launch {
                PlaylistRepo.loginXtream(name.text.toString(), server.text.toString(), user.text.toString(), pass.text.toString(),
                    PlaylistRepo.parseServers(spare.text.toString()))
                    .onSuccess { saved(act, it, onChanged); h.dismiss() }
                    .onFailure {
                        h.primary.isEnabled = true; h.primary.text = "تسجيل الدخول"
                        Toast.makeText(act, "فشل: ${it.message}", Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    private fun addStalker(act: Activity, scope: LifecycleCoroutineScope, onChanged: () -> Unit) {
        val name = field(act, "اسم القائمة")
        val portal = field(act, "عنوان البورتال (مثال: http://example.com:80/c/)")
        val mac = field(act, "عنوان MAC المسجّل باشتراكك (00:1A:79:..)")
        AjDialog.form(act, "Stalker / MAG", listOf(name, portal, mac), "تسجيل الدخول", R.drawable.ic_playlist) { h ->
            if (portal.text.isBlank() || mac.text.isBlank()) {
                Toast.makeText(act, "عبّي عنوان البورتال وعنوان MAC", Toast.LENGTH_SHORT).show()
                return@form
            }
            h.primary.isEnabled = false
            h.primary.text = "جاري التحقق..."
            scope.launch {
                PlaylistRepo.loginStalker(name.text.toString(), portal.text.toString(), mac.text.toString())
                    .onSuccess { saved(act, it, onChanged); h.dismiss() }
                    .onFailure {
                        h.primary.isEnabled = true; h.primary.text = "تسجيل الدخول"
                        Toast.makeText(act, "فشل: ${it.message}", Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    private fun addM3u(act: Activity, scope: LifecycleCoroutineScope, onChanged: () -> Unit) {
        val name = field(act, "اسم القائمة")
        val url = field(act, "رابط M3U (يبدأ بـ http)")
        AjDialog.form(act, "رابط M3U", listOf(name, url), "إضافة", R.drawable.ic_playlist) { h ->
            h.primary.isEnabled = false
            h.primary.text = "جاري الفحص..."
            scope.launch {
                PlaylistRepo.checkM3u(name.text.toString(), url.text.toString())
                    .onSuccess { saved(act, it, onChanged); h.dismiss() }
                    .onFailure {
                        h.primary.isEnabled = true; h.primary.text = "إضافة"
                        Toast.makeText(act, "فشل: ${it.message}", Toast.LENGTH_LONG).show()
                    }
            }
        }
    }

    /** Adds a link to "المحتوى المجاني الكامل" and switches to it. */
    fun addRepo(act: Activity, scope: LifecycleCoroutineScope, onChanged: () -> Unit) {
        val url = field(act, "رابط repo.json أو catalog.json أو M3U")
        AjDialog.form(act, "إضافة Repo — أضف فقط رابطًا تثق بصاحبه", listOf(url), "إضافة", R.drawable.ic_nav_sources) { h ->
            val link = url.text.toString().trim()
            h.primary.isEnabled = false
            h.primary.text = "جاري الفحص..."
            scope.launch {
                val found = if (link.startsWith("http")) runCatching { PowerFreeProvider.describe(link) }.getOrNull() else null
                if (found == null) {
                    h.primary.isEnabled = true; h.primary.text = "إضافة"
                    Toast.makeText(act, "الرابط لا يفتح أو نوعه غير مدعوم", Toast.LENGTH_LONG).show()
                    return@launch
                }
                PowerFreeLinks.add(act, link)
                PowerFreeProvider.linksChanged()
                PlaylistRepo.setActive(act, PlaylistRepo.POWER_FREE_INDEX)
                Toast.makeText(act, "تمت الإضافة — $found", Toast.LENGTH_LONG).show()
                h.dismiss()
                changed(act, onChanged)
            }
        }
    }

    private fun saved(act: Activity, p: Playlist, onChanged: () -> Unit) {
        PlaylistRepo.save(act, p)
        val what = if (p.isXtream || p.isStalker) "البث المباشر والأفلام والمسلسلات" else "البث المباشر"
        Toast.makeText(act, "تمت إضافة \"${p.name}\" وتفعيلها — $what من اشتراكك", Toast.LENGTH_LONG).show()
        changed(act, onChanged)
    }

    fun subscription(act: Activity) {
        val p = PlaylistRepo.active(act)
        if (PlaylistRepo.isPowerFree(act)) {
            AjDialog.message(act, "تفاصيل القائمة الحالية",
                "القائمة النشطة حالياً: المحتوى المجاني الكامل.\nمحتوى مجاني مفتوح للجميع، ويتحدث تلقائياً كلما أضيف محتوى جديد." +
                    Cs3Extensions.summary().let { if (it.isBlank()) "" else "\n$it" }, icon = R.drawable.ic_nav_info)
            return
        }
        if (p == null) return
        val expiry = if (p.expiry > 0) SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date(p.expiry * 1000))
            else if (p.isStalker) p.password.ifBlank { "غير معروف" } else "Unlimited"
        val msg = buildString {
            append("اسم القائمة: ${p.name}\n")
            append("نوع الاشتراك: ${p.kind}\n")
            if (p.isXtream) append("اسم المستخدم: ${p.username}\n")
            if (p.isStalker) append("عنوان MAC: ${p.username}\n")
            if (p.isXtream) append("السيرفرات الاحتياطية: ${p.backups.size}\n")
            append("عنوان الخادم (DNS): •••••••••••• (محمي)\n")
            append("تاريخ الانتهاء: $expiry\n")
            append("حالة الاتصال: ${if (p.status.equals("Active", true)) "نشط ومتصل" else p.status}")
        }
        AjDialog.message(act, "تفاصيل الاشتراك الحالي", msg, "إغلاق", icon = R.drawable.ic_nav_info)
    }

}
