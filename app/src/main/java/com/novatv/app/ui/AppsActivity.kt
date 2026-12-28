package com.novatv.app.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.novatv.app.databinding.ActivitySettingsBinding
import com.novatv.app.databinding.ItemSettingBinding
import com.novatv.app.util.ThemeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The device's other apps: with ALJOUD+ as the home screen, this is the way to them. */
class AppsActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(ThemeManager.wrapScale(newBase))
    }

    private class App(val name: String, val icon: Drawable, val open: Intent)

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.apply(this)
        super.onCreate(savedInstanceState)
        val binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.btnBackSettings.setOnClickListener { finish() }
        binding.tvDeviceInfo.visibility = View.GONE
        binding.tvSettingsTitle.text = "تطبيقات الجهاز"
        binding.tvSettingsSubtitle.text = "اختر تطبيقاً لفتحه"
        binding.rvSettings.layoutManager = GridLayoutManager(this, 3)
        lifecycleScope.launch {
            val apps = withContext(Dispatchers.IO) { installed() }
            binding.rvSettings.adapter = object : RecyclerView.Adapter<Card>() {
                override fun getItemCount() = apps.size
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Card(ItemSettingBinding.inflate(layoutInflater, parent, false))
                override fun onBindViewHolder(h: Card, i: Int) {
                    h.b.tvSettingTitle.text = apps[i].name
                    h.b.tvSettingSubtitle.visibility = View.GONE
                    h.b.tvSettingNewBadge.visibility = View.GONE
                    h.b.tvSettingBadge.visibility = View.GONE
                    h.b.imgSettingIcon.imageTintList = null
                    h.b.imgSettingIcon.setImageDrawable(apps[i].icon)
                    h.b.settingItemRoot.setOnClickListener {
                        runCatching { startActivity(apps[i].open) }.onFailure { Toast.makeText(this@AppsActivity, "تعذر فتح التطبيق", Toast.LENGTH_SHORT).show() }
                    }
                }
            }
        }
    }

    private class Card(val b: ItemSettingBinding) : RecyclerView.ViewHolder(b.root)

    /** TV apps first shown by their TV entry, the others by the phone one. */
    private fun installed(): List<App> = listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
        .flatMap { packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(it), 0) }
        .filter { it.activityInfo.packageName != packageName }
        .distinctBy { it.activityInfo.packageName }
        .map { r ->
            App(r.loadLabel(packageManager).toString(), r.loadIcon(packageManager),
                Intent(Intent.ACTION_MAIN).setComponent(ComponentName(r.activityInfo.packageName, r.activityInfo.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        .sortedBy { it.name.lowercase() }

    companion object {
        private fun home(ctx: Context) = ComponentName(ctx, "com.novatv.app.ui.HomeLauncher")

        /** Whether ALJOUD+ is offered as a home screen. Off until the user asks for it. */
        fun isHome(ctx: Context) =
            ctx.packageManager.getComponentEnabledSetting(home(ctx)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

        fun setHome(ctx: Context, on: Boolean) {
            ctx.packageManager.setComponentEnabledSetting(home(ctx),
                if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        }

        /** Android's own choice between home screens. */
        fun chooseHome(ctx: Context) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                .onFailure { runCatching { ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        }
    }
}
