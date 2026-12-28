package com.novatv.app.util

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.novatv.app.data.AppConfig
import com.novatv.app.data.StreamSource

/** How a link is opened, the same way for watching and for downloading. */
object Streams {
    fun http(src: StreamSource): DefaultHttpDataSource.Factory {
        val headers = buildMap {
            put("Accept", "*/*")
            put("Referer", src.referer.ifBlank { guessReferer(src.url) })
            putAll(src.headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) })
        }
        return DefaultHttpDataSource.Factory()
            .setUserAgent(src.headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value ?: AppConfig.userAgent())
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20000)
            .setReadTimeoutMs(30000)
            .setDefaultRequestProperties(headers)
    }

    private fun guessReferer(url: String): String = when {
        url.contains("ifilm", true) || url.contains("presstv", true) -> "https://ifilmtv.ir/"
        else -> try { val u = Uri.parse(url); "${u.scheme}://${u.host}/" } catch (_: Exception) { "https://google.com/" }
    }

    fun mimeOf(src: StreamSource): String? {
        val lower = src.url.lowercase()
        return when {
            src.isHls || lower.contains(".m3u8") -> MimeTypes.APPLICATION_M3U8
            src.isDash || lower.contains(".mpd") -> MimeTypes.APPLICATION_MPD
            lower.contains(".mp4") -> MimeTypes.VIDEO_MP4
            else -> null
        }
    }

    fun subtitle(url: String, label: String): MediaItem.SubtitleConfiguration =
        MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
            .setMimeType(if (url.substringBefore('?').endsWith(".vtt", true)) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
            .setLabel(label)
            .build()

    /** The device's own decoders first; FFmpeg for sound it cannot play (AC3, E-AC3, DTS, TrueHD...). */
    fun renderers(ctx: Context): DefaultRenderersFactory = DefaultRenderersFactory(ctx)
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setEnableDecoderFallback(true)

    /** Writes in the log which decoder plays the sound, and calls [onNoSound] when there is sound but nothing can play it. */
    fun watchAudio(exo: ExoPlayer, onNoSound: () -> Unit) {
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(t: AnalyticsListener.EventTime, name: String, at: Long, took: Long) {
                Log.i("Audio", "decoder $name for ${exo.audioFormat?.sampleMimeType}")
            }
        })
        exo.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                if (audio.isNotEmpty() && audio.none { it.isSupported }) {
                    val f: Format = audio.first().getTrackFormat(0)
                    Log.w("Audio", "not supported: ${f.sampleMimeType}")
                    onNoSound()
                }
            }
        })
    }
}
