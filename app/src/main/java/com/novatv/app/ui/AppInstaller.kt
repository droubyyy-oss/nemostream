package com.novatv.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.lifecycleScope
import com.novatv.app.BuildConfig
import com.novatv.app.R
import com.novatv.app.data.AppReleases
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Downloads a version of the app and hands it to Android's installer. Create it with the screen (before onStart). */
class AppInstaller(private val act: AppCompatActivity) {
    private var waiting: File? = null

    /** Back from "allow this app to install apps". */
    private val allowInstall = act.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        waiting?.let { f -> waiting = null; if (mayInstall()) install(f) else toast("بدون هذا الإذن ما بقدر أثبّت النسخة") }
    }

    /** Before Android 10 the shared Downloads folder needs a permission. */
    private val allowStorage = act.registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        waiting?.let { f -> waiting = null; if (ok) saveThenUninstall(f) else toast("بدون إذن التخزين ما بقدر أحفظ النسخة") }
    }

    private fun toast(s: String) = Toast.makeText(act, s, Toast.LENGTH_LONG).show()

    fun ask(r: AppReleases.Release) {
        val text = if (r.needsUninstall)
            "أندرويد ما بيسمح تثبيت v${r.version} فوق النسخة الحالية، فلازم تنحذف الحالية أول.\n\n" +
                "بنزّل الملف على مجلد التنزيلات (Downloads)، وبعد الحذف افتحه من هناك وثبّته.\n\n" +
                "انتبه: بتنمسح القوائم والمفضلة والإعدادات والأفلام المنزّلة."
        else "النسخة v${r.version}${if (r.size > 0) " • " + size(r.size) else ""}\nبتتثبّت فوق الحالية، وقوائمك وإعداداتك بتضل."
        AjDialog.confirm(act, if (r.isNewer) "تحديث التطبيق" else "تثبيت نسخة أقدم", text, "تنزيل وتثبيت", { download(r) }, R.drawable.ic_download_cloud)
    }

    private fun download(r: AppReleases.Release) {
        val h = AjDialog.message(act, "تنزيل v${r.version}", "جاري التنزيل... 0%", primary = "إلغاء", icon = R.drawable.ic_download_cloud)
        var downloading = true
        val job = act.lifecycleScope.launch {
            try {
                val f = AppReleases.download(act, r) { h.binding.ajDialogMessage.text = "جاري التنزيل... $it%" }
                downloading = false
                h.dismiss()
                val code = withContext(Dispatchers.IO) { codeOf(f) } ?: error("الملف مش صالح للتثبيت")
                Log.i("Update", "ready: v${r.version}, code $code, installed ${BuildConfig.VERSION_CODE}")
                if (code < BuildConfig.VERSION_CODE) keep(f) else install(f)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Update", "v${r.version}", e)
                downloading = false
                h.dismiss()
                toast(if (e is IllegalStateException) e.message.orEmpty() else "انقطع التنزيل، تأكد من الإنترنت وجرّب مرة ثانية")
            }
        }
        h.dialog.setOnDismissListener { if (downloading) job.cancel() } // closed by the user
    }

    private fun codeOf(f: File): Long? =
        act.packageManager.getPackageArchiveInfo(f.path, 0)?.takeIf { it.packageName == act.packageName }?.let { PackageInfoCompat.getLongVersionCode(it) }

    private fun mayInstall() = Build.VERSION.SDK_INT < 26 || act.packageManager.canRequestPackageInstalls()

    private fun install(f: File) {
        if (!mayInstall()) {
            waiting = f
            toast("فعّل السماح للتطبيق بتثبيت التطبيقات، ثم ارجع")
            try {
                allowInstall.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            } catch (e: ActivityNotFoundException) {
                waiting = null
                toast("فعّل \"مصادر غير معروفة\" لتطبيق الجود+ من إعدادات الجهاز، ثم جرّب من جديد")
            }
            return
        }
        val uri = FileProvider.getUriForFile(act, "${act.packageName}.files", f)
        runCatching {
            act.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { toast("تعذر فتح مثبّت التطبيقات على هذا الجهاز") }
    }

    private fun keep(f: File) {
        if (Build.VERSION.SDK_INT < 29 && act.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            waiting = f
            allowStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else saveThenUninstall(f)
    }

    /** The app's own files go away with it: the APK must be in the shared Downloads folder first. */
    private fun saveThenUninstall(f: File) {
        act.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { copyToDownloads(f) }.onFailure { Log.w("Update", "save", it) }.isSuccess }
            if (!ok) { toast("تعذر حفظ الملف في التنزيلات"); return@launch }
            Log.i("Update", "saved to Downloads: ${f.name}")
            AjDialog.message(act, "الملف جاهز", "انحفظ ${f.name} في مجلد التنزيلات (Downloads).\n\nاحذف النسخة الحالية، ثم افتح الملف من هناك.",
                primary = "حذف الحالية", secondary = "لاحقاً", icon = R.drawable.ic_download_cloud, onPrimary = {
                    runCatching { act.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${act.packageName}"))) }
                        .onFailure { toast("احذف التطبيق من إعدادات الجهاز") }
                })
        }
    }

    private fun copyToDownloads(f: File) {
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = act.contentResolver
            val v = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, f.name); put(MediaStore.Downloads.MIME_TYPE, APK) }
            val uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: error("no Downloads folder")
            cr.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
            f.copyTo(File(dir, f.name), overwrite = true)
        }
    }

    companion object {
        private const val APK = "application/vnd.android.package-archive"
        fun size(bytes: Long) = String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
    }
}
