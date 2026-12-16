package com.tvi.player.player

import android.content.Context
import android.net.Uri
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.roundToInt

data class EnhancementConfig(
    val masterEnabled: Boolean = false, // مطفأ افتراضياً
    val contrastStep: Int = 0,          // -5 .. +5
    val saturationStep: Int = 0,        // -5 .. +5
    val brightnessStep: Int = 0,        // -5 .. +5
    val gammaStep: Int = 0,             // -5 .. +5 (توضيح الظلال)
    val deinterlaceYadif2x: Boolean = false
)

data class StreamHudInfo(
    val qualityLabel: String = "--",    // SD, HD, FHD, 2K, 4K
    val fps: String = "--",
    val bitrateKbps: Int = 0,
    val ratingText: String = "--"       // مثال: 5/4
)

data class AudioTrackOption(
    val id: Int,
    val name: String
)

class TviPlayerEngine(private val context: Context) {
    private var libVlc: LibVLC? = null
    private var mediaPlayer: MediaPlayer? = null
    private var currentUrl: String? = null
    private var lastConfig: EnhancementConfig = EnhancementConfig()

    fun init(bufferMs: Int = 1500, userAgent: String = "TVi-Player/1.4") {
        if (libVlc != null) return
        val options = arrayListOf(
            "--network-caching=$bufferMs",
            "--live-caching=$bufferMs",
            "--clock-jitter=0",
            "--clock-synchro=0",
            "--http-user-agent=$userAgent",
            "--audio-filter=normvol",
            "--avcodec-hw=any"
        )
        libVlc = LibVLC(context, options)
        mediaPlayer = MediaPlayer(libVlc)
    }

    fun attachView(videoLayout: VLCVideoLayout) {
        if (libVlc == null) init()
        // استخدام SurfaceView (false) للحصول على سلاسة 50/60fps حقيقية وحدّة عالية بدون ثقل
        mediaPlayer?.attachViews(videoLayout, null, false, false)
    }

    fun play(url: String, config: EnhancementConfig) {
        if (libVlc == null) init()
        currentUrl = url
        lastConfig = config
        val vlc = libVlc ?: return

        val media = Media(vlc, Uri.parse(url)).apply {
            // تفعيل فك التشفير العتادي الكامل
            setHWDecoderEnabled(true, true)
            applyVlcEnhancements(this, config)
        }
        mediaPlayer?.media = media
        media.release()
        mediaPlayer?.play()
    }

    fun applyEnhancements(config: EnhancementConfig) {
        lastConfig = config
        val url = currentUrl ?: return
        play(url, config)
    }

    private fun applyVlcEnhancements(media: Media, config: EnhancementConfig) {
        if (!config.masterEnabled) return

        if (config.deinterlaceYadif2x) {
            media.addOption(":deinterlace=1")
            media.addOption(":deinterlace-mode=yadif2x")
        }

        val hasColorChanges = config.contrastStep != 0 || config.saturationStep != 0 ||
            config.brightnessStep != 0 || config.gammaStep != 0

        if (hasColorChanges) {
            val contrast = (1.0f + config.contrastStep * 0.08f).coerceIn(0.5f, 1.8f)
            val saturation = (1.0f + config.saturationStep * 0.12f).coerceIn(0.3f, 2.0f)
            val brightness = (1.0f + config.brightnessStep * 0.06f).coerceIn(0.6f, 1.5f)
            val gamma = (1.0f + config.gammaStep * 0.08f).coerceIn(0.6f, 1.6f)

            media.addOption(":video-filter=adjust")
            media.addOption(":contrast=$contrast")
            media.addOption(":saturation=$saturation")
            media.addOption(":brightness=$brightness")
            media.addOption(":gamma=$gamma")
        }
    }

    // إيقاف البث مؤقتاً عند الخروج للشاشة الرئيسية بدون تدمير المحرك
    fun stopPlayback() {
        mediaPlayer?.stop()
    }

    // استئناف آخر قناة تلقائياً عند العودة للتطبيق
    fun resumePlayback() {
        val url = currentUrl ?: return
        if (mediaPlayer?.isPlaying != true) {
            play(url, lastConfig)
        }
    }

    fun getAudioTracks(): List<AudioTrackOption> {
        val tracks = mediaPlayer?.audioTracks ?: return emptyList()
        return tracks.map { AudioTrackOption(it.id, it.name ?: "مسار ${it.id}") }
    }

    fun getCurrentAudioTrackId(): Int = mediaPlayer?.audioTrack ?: -1

    fun selectAudioTrack(trackId: Int) {
        mediaPlayer?.setAudioTrack(trackId)
    }

    fun getLiveHudInfo(): StreamHudInfo {
        val mp = mediaPlayer ?: return StreamHudInfo()
        val media = mp.media

        // محاولة القراءة من المسار الحالي، أو البحث الاحتياطي في مسارات البث
        var videoTrack = mp.currentVideoTrack
        if ((videoTrack == null || videoTrack.width <= 0) && media != null) {
            for (i in 0 until media.trackCount) {
                val t = media.getTrack(i)
                if (t is Media.VideoTrack && t.width > 0) {
                    videoTrack = t
                    break
                }
            }
        }

        val width = videoTrack?.width ?: 0
        val height = videoTrack?.height ?: 0

        val qualityLabel = when {
            height >= 2100 || width >= 3800 -> "4K"
            height >= 1400 -> "2K"
            height >= 1000 -> "FHD"
            height >= 700 -> "HD"
            height > 0 -> "SD"
            else -> "--"
        }

        val fpsNum = videoTrack?.frameRateNum ?: 0
        val fpsDen = videoTrack?.frameRateDen ?: 0
        val fpsVal = if (fpsDen > 0 && fpsNum > 0) {
            (fpsNum.toFloat() / fpsDen.toFloat()).roundToInt()
        } else 0

        val stats = media?.stats
        val liveBitrateKbps = when {
            stats != null && stats.demuxBitrate > 0f -> (stats.demuxBitrate * 8000f).toInt()
            stats != null && stats.inputBitrate > 0f -> (stats.inputBitrate * 8000f).toInt()
            videoTrack != null && videoTrack.bitrate > 0 -> videoTrack.bitrate / 1000
            else -> 0
        }

        // حساب تقييم البث من 5 بناءً على الدقة + الفريمات + البيتريت + ثبات الصورة
        val ratingText = if (height > 0 || liveBitrateKbps > 0) {
            var score = 0.0
            score += when (qualityLabel) {
                "4K" -> 2.0
                "2K" -> 1.75
                "FHD" -> 1.5
                "HD" -> 1.0
                else -> 0.5
            }
            score += when {
                fpsVal >= 48 -> 1.5
                fpsVal >= 24 -> 0.75
                else -> 0.25
            }
            score += when {
                liveBitrateKbps >= 6000 -> 1.0
                liveBitrateKbps >= 3000 -> 0.65
                liveBitrateKbps >= 1000 -> 0.35
                else -> 0.1
            }
            val lostPics = stats?.lostPictures ?: 0
            score += when {
                lostPics == 0 -> 0.5
                lostPics <= 5 -> 0.25
                else -> 0.0
            }
            val finalScore = score.roundToInt().coerceIn(1, 5)
            "5/$finalScore"
        } else {
            "--"
        }

        return StreamHudInfo(
            qualityLabel = qualityLabel,
            fps = if (fpsVal > 0) "${fpsVal}fps" else "--",
            bitrateKbps = liveBitrateKbps,
            ratingText = ratingText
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
