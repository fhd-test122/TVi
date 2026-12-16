package com.tvi.player.player

import android.content.Context
import android.net.Uri
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

data class EnhancementConfig(
    val masterEnabled: Boolean = false,       // مطفأ افتراضياً
    val sharpenLevel: Float = 0f,             // 0.0 -> 1.0
    val deinterlaceYadif2x: Boolean = false,  // تنعيم قنوات 1080i
    val contrast: Float = 1.0f,               // 0.8 -> 1.4
    val saturation: Float = 1.0f              // 0.8 -> 1.4
)

data class StreamHudInfo(
    val resolution: String = "--",
    val fps: String = "--",
    val codec: String = "--",
    val bitrateKbps: Int = 0
)

class TviPlayerEngine(private val context: Context) {
    private var libVlc: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var currentUrl: String? = null

    fun init(bufferMs: Int = 1500, userAgent: String = "TVi-Player/1.0") {
        if (libVlc != null) return
        val options = arrayListOf(
            "--network-caching=$bufferMs",
            "--live-caching=$bufferMs",
            "--clock-jitter=0",
            "--clock-synchro=0",
            "--http-user-agent=$userAgent",
            "--audio-filter=normvol"
        )
        libVlc = LibVLC(context, options)
        mediaPlayer = MediaPlayer(libVlc)
    }

    fun attachView(videoLayout: VLCVideoLayout) {
        if (libVlc == null) init()
        // تفعيل TextureView (true) لضمان ظهور الصورة فوقها القوائم الشفافة بدون شاشة سوداء
        mediaPlayer?.attachViews(videoLayout, null, false, true)
    }

    fun detachView() {
        mediaPlayer?.detachViews()
    }

    fun play(url: String, config: EnhancementConfig) {
        currentUrl = url
        val vlc = libVlc ?: return
        val media = Media(vlc, Uri.parse(url)).apply {
            setHWDecoderEnabled(true, false) // فك تشفير عتادي لـ 4K 60fps
            applyEnhancements(this, config)
        }
        mediaPlayer?.media = media
        media.release()
        mediaPlayer?.play()
    }

    fun reloadWithEnhancement(config: EnhancementConfig) {
        val url = currentUrl ?: return
        play(url, config)
    }

    private fun applyEnhancements(media: Media, config: EnhancementConfig) {
        if (!config.masterEnabled) return

        val filters = mutableListOf<String>()
        if (config.deinterlaceYadif2x) {
            media.addOption(":deinterlace=1")
            media.addOption(":deinterlace-mode=yadif2x")
        }
        if (config.sharpenLevel > 0f) {
            filters.add("sharpen")
            media.addOption(":sharpen-sigma=${config.sharpenLevel}")
        }
        if (config.contrast != 1.0f || config.saturation != 1.0f) {
            filters.add("adjust")
            media.addOption(":contrast=${config.contrast}")
            media.addOption(":saturation=${config.saturation}")
        }
        if (filters.isNotEmpty()) {
            media.addOption(":video-filter=${filters.joinToString(":")}")
        }
    }

    fun getLiveHudInfo(): StreamHudInfo {
        val track = mediaPlayer?.currentVideoTrack ?: return StreamHudInfo()
        val fpsVal = if (track.frameRateDen > 0) track.frameRateNum / track.frameRateDen else 0
        return StreamHudInfo(
            resolution = "${track.width}x${track.height}",
            fps = if (fpsVal > 0) "${fpsVal}fps" else "--",
            codec = track.codec ?: "--",
            bitrateKbps = track.bitrate / 1000
        )
    }

    fun release() {
        mediaPlayer?.stop()
        mediaPlayer?.detachViews()
        mediaPlayer?.release()
        libVlc?.release()
        mediaPlayer = null
        libVlc = null
    }
}
