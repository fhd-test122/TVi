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
    val masterEnabled: Boolean = false, // مطفأ افتراضياً
    val contrastStep: Int = 0,          // -5 .. +5
    val saturationStep: Int = 0,        // -5 .. +5
    val brightnessStep: Int = 0,        // -5 .. +5
    val warmthStep: Int = 0,            // -5 .. +5 (حرارة الألوان)
    val shadowStep: Int = 0             // -5 .. +5 (توضيح الظلال)
)

data class StreamHudInfo(
    val resolution: String = "--",
    val fps: String = "--",
    val codec: String = "--",
    val bitrateKbps: Int = 0
)

data class AudioTrackOption(
    val id: Int,
    val name: String
)

class TviPlayerEngine(private val context: Context) {
    private var libVlc: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var currentUrl: String? = null
    private var attachedLayout: VLCVideoLayout? = null

    fun init(bufferMs: Int = 1500, userAgent: String = "TVi-Player/1.3") {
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
        }
        mediaPlayer?.media = media
        media.release()
        mediaPlayer?.play()
        applyLiveVisualEnhancement(config)
    }

    // تطبيق فوري للتحسينات الخمسة عبر معالج الرسوميات دون إعادة تشغيل الفيديو
    fun applyLiveVisualEnhancement(config: EnhancementConfig) {
        val layout = attachedLayout ?: return
        if (!config.masterEnabled) {
            layout.setLayerType(View.LAYER_TYPE_NONE, null)
            return
        }

        val saturation = (1.0f + config.saturationStep * 0.1f).coerceIn(0.4f, 1.8f)
        val contrast = (1.0f + config.contrastStep * 0.08f).coerceIn(0.6f, 1.6f)
        val brightness = config.brightnessStep * 10f
        val shadowLift = config.shadowStep * 6f
        val redScale = (1.0f + config.warmthStep * 0.04f).coerceIn(0.8f, 1.25f)
        val blueScale = (1.0f - config.warmthStep * 0.04f).coerceIn(0.8f, 1.25f)

        val satMatrix = ColorMatrix().apply { setSaturation(saturation) }

        val t = (1f - contrast) * 128f + brightness + shadowLift
        val colorAdjustMatrix = ColorMatrix(
            floatArrayOf(
                contrast * redScale, 0f, 0f, 0f, t,
                0f, contrast, 0f, 0f, t,
                0f, 0f, contrast * blueScale, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )

        satMatrix.postConcat(colorAdjustMatrix)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(satMatrix)
        }
        layout.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    // قراءة مسارات الصوت المتاحة داخل نفس القناة
    fun getAudioTracks(): List<AudioTrackOption> {
        val tracks = mediaPlayer?.audioTracks ?: return emptyList()
        return tracks.map { AudioTrackOption(it.id, it.name ?: "مسار ${it.id}") }
    }

    fun getCurrentAudioTrackId(): Int = mediaPlayer?.audioTrack ?: -1

    fun selectAudioTrack(trackId: Int) {
        mediaPlayer?.setAudioTrack(trackId)
    }

    // قراءة الدقة والإطارات والبيتريت الحقيقي من إحصائيات البث المباشر
    fun getLiveHudInfo(): StreamHudInfo {
        val mp = mediaPlayer ?: return StreamHudInfo()
        val track = mp.currentVideoTrack
        val stats = mp.media?.stats

        val fpsVal = if (track != null && track.frameRateDen > 0) {
            track.frameRateNum / track.frameRateDen
        } else 0

        val liveBitrateKbps = when {
            stats != null && stats.demuxBitrate > 0f -> (stats.demuxBitrate * 8000f).toInt()
            stats != null && stats.inputBitrate > 0f -> (stats.inputBitrate * 8000f).toInt()
            track != null && track.bitrate > 0 -> track.bitrate / 1000
            else -> 0
        }

        return StreamHudInfo(
            resolution = if (track != null && track.width > 0) "${track.width}x${track.height}" else "--",
            fps = if (fpsVal > 0) "${fpsVal}fps" else "--",
            codec = track?.codec ?: "--",
            bitrateKbps = liveBitrateKbps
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
