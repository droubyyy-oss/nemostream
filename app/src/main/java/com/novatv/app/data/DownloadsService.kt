package com.novatv.app.data

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import com.novatv.app.R
import com.novatv.app.ui.DownloadsActivity

/** Keeps downloads going, with a notification, while the app is not on the screen. */
class DownloadsService : DownloadService(77, 1000L, CHANNEL, R.string.downloads_channel, 0) {
    override fun getDownloadManager(): DownloadManager = Downloads.manager
    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, DownloadsActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val title = downloads.firstOrNull { it.state == Download.STATE_DOWNLOADING }?.let { runCatching { Downloads.Info.of(it.request).title }.getOrNull() }
        return DownloadNotificationHelper(this, CHANNEL).buildProgressNotification(this, R.drawable.ic_download_cloud, open, title, downloads, notMetRequirements)
    }

    private companion object { const val CHANNEL = "downloads" }
}
