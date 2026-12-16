package com.tvi.player.player

import android.content.Context
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.view.View
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

data class EnhancementConfig(
    val masterEnabled: Boolean = false,       // مطفأ افتراضياً
    val contrast: Float = 1.0f,               // 1.0 -> 1.4 (فوري بدون إعادة تشغيل)
    val saturation: Float = 1.0f,             // 1.0 -> 1.5 (فوري بدون إعادة تشغيل)
    val brightness: Float = 0f,               // -20 -> +30 (فوري بدون إعادة تشغيل)
    val deinterlaceYadif2x: Boolean = false,  // تنعيم قنوات 1080i (يتطلب تحديث البث)
    val sharpenLevel: Float = 0f              // حدة المحرك (يتطلب تحديث البث)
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
    private var attachedLayout: VLCVideoLayout? = null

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
        attachedLayout = videoLayout
        mediaPlayer?.attachViews(videoLayout, null, false, true)
    }

    fun play(url: String, config: EnhancementConfig) {
        currentUrl = url
        val vlc = libVlc ?: return
        val media = Media(vlc, Uri.parse(url)).apply {
            setHWDecoderEnabled(true, false)
            applyEngineFilters(this, config)
        }
        mediaPlayer?.media = media
        media.release()
        mediaPlayer?.play()
        applyLiveVisualEnhancement(config)
    }

    // تطبيق التباين والألوان والسطوع لحظياً على الصورة بدون إيقاف أو إعادة تشغيل الفيديو
    fun applyLiveVisualEnhancement(config: EnhancementConfig) {
        val layout = attachedLayout ?: return
        if (!config.masterEnabled) {
            layout.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }

        val satMatrix = ColorMatrix().apply {
            setSaturation(config.saturation)
        }

        val c = config.contrast
        val b = config.brightness
        val t = (1f - c) * 128f + b
        val contrastBrightnessMatrix = ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )

        satMatrix.postConcat(contrastBrightnessMatrix)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(satMatrix)
        }
        layout.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    // إعادة تحميل البث فقط عند تفعيل فلاتر المحرك (تنعيم 1080i أو حدة VLC)
    fun reloadEngineFilters(config: EnhancementConfig) {
        val url = currentUrl ?: return
        play(url, config)
    }

    private fun applyEngineFilters(media: Media, config: EnhancementConfig) {
        if (!config.masterEnabled) return

        if (config.deinterlaceYadif2x) {
            media.addOption(":deinterlace=1")
            media.addOption(":deinterlace-mode=yadif2x")
        }
        if (config.sharpenLevel > 0f) {
            media.addOption(":video-filter=sharpen")
            media.addOption(":sharpen-sigma=${config.sharpenLevel}")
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
        attachedLayout = null
    }
}
