package com.tvi.player.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.RgbAdjustment
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import java.nio.ByteBuffer
import java.util.ArrayDeque
import kotlin.math.roundToInt

data class EnhancementConfig(
    val masterEnabled: Boolean = false, // مطفأ افتراضياً لضمان أعلى أداء خام
    val contrastStep: Int = 0,          // -5 .. +5
    val saturationStep: Int = 0,        // -5 .. +5
    val brightnessStep: Int = 0,        // -5 .. +5
    val warmthStep: Int = 0             // -5 .. +5
)

data class StreamHudInfo(
    val qualityLabel: String = "--",
    val fps: String = "--",
    val bitrateKbps: Int = 0,
    val ratingText: String = "--"
)

data class AudioTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val name: String,
    val isSelected: Boolean
)

// معالج تأخير صوتي مخصص لمزامنة الصوت الخارجي بدقة
@OptIn(UnstableApi::class)
class DelayAudioProcessor : BaseAudioProcessor() {
    @Volatile
    private var delayMs: Long = 0L
    private val queue = ArrayDeque<ByteArray>()
    private var queuedBytes = 0
    private var bytesPerSecond = 192000

    fun setDelayMs(ms: Long) {
        delayMs = ms.coerceIn(0L, 60000L)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val sampleBytes = if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) 2 else 2
        bytesPerSecond = inputAudioFormat.sampleRate * inputAudioFormat.channelCount * sampleBytes
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val targetBytes = ((bytesPerSecond.toLong() * delayMs) / 1000L).toInt()
        if (targetBytes <= 0) {
            queue.clear()
            queuedBytes = 0
            val out = replaceOutputBuffer(remaining)
            out.put(inputBuffer)
            out.flip()
            return
        }

        val chunk = ByteArray(remaining)
        inputBuffer.get(chunk)
        queue.addLast(chunk)
        queuedBytes += remaining

        if (queuedBytes >= targetBytes) {
            val next = queue.pollFirst() ?: return
            queuedBytes -= next.size
            val out = replaceOutputBuffer(next.size)
            out.put(next)
            out.flip()
        } else {
            val out = replaceOutputBuffer(0)
            out.flip()
        }
    }

    override fun onFlush() {
        queue.clear()
        queuedBytes = 0
    }

    override fun onReset() {
        queue.clear()
        queuedBytes = 0
    }
}

@OptIn(UnstableApi::class)
class TviPlayerEngine(private val context: Context) {
    private var exoPlayer: ExoPlayer? = null
    private var audioPlayer: ExoPlayer? = null
    private val delayAudioProcessor = DelayAudioProcessor()

    private var currentUrl: String? = null
    private var lastConfig: EnhancementConfig = EnhancementConfig()

    fun init(userAgent: String = "TVi-Player/1.5") {
        if (exoPlayer != null) return

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)

        val mediaSourceFactory = DefaultMediaSourceFactory(context)
            .setDataSourceFactory(httpFactory)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1500, 15000, 1000, 1500)
            .build()

        // 1. المشغل الرئيسي للفيديو (50/60fps عتادي + فلاتر GPU)
        exoPlayer = ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .build()

        // 2. مشغل صوتي مستقل للصوتيات الخارجية وقنوات الصوت الثابتة (بدون فيديو)
        val audioRenderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(delayAudioProcessor))
                    .build()
            }
        }

        audioPlayer = ExoPlayer.Builder(context, audioRenderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .build().apply {
                // تعطيل مسار الفيديو في مشغل الصوت ليكون خفيفاً جداً
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
            }
    }

    fun attachPlayerView(playerView: PlayerView) {
        if (exoPlayer == null) init()
        playerView.useController = false
        playerView.keepScreenOn = true
        playerView.player = exoPlayer
    }

    fun play(url: String, config: EnhancementConfig) {
        if (exoPlayer == null) init()
        currentUrl = url
        lastConfig = config

        audioPlayer?.stop()
        exoPlayer?.volume = 1f
        applyGpuEnhancements(config)

        exoPlayer?.setMediaItem(MediaItem.fromUri(url))
        exoPlayer?.prepare()
        exoPlayer?.playWhenReady = true
    }

    // تطبيق فلاتر الصورة عبر معالج الرسوميات (GPU Effects)
    fun applyGpuEnhancements(config: EnhancementConfig) {
        lastConfig = config
        val player = exoPlayer ?: return
        val effects = mutableListOf<Effect>()

        if (config.masterEnabled) {
            if (config.contrastStep != 0) {
                val contrastVal = (config.contrastStep * 0.12f).coerceIn(-0.6f, 0.6f)
                effects.add(Contrast(contrastVal))
            }
            if (config.saturationStep != 0 || config.brightnessStep != 0) {
                val hsl = HslAdjustment.Builder()
                    .adjustSaturation(config.saturationStep * 15f)
                    .adjustLightness(config.brightnessStep * 8f)
                    .build()
                effects.add(hsl)
            }
            if (config.warmthStep != 0) {
                val red = (1.0f + config.warmthStep * 0.04f).coerceIn(0.8f, 1.25f)
                val blue = (1.0f - config.warmthStep * 0.04f).coerceIn(0.8f, 1.25f)
                val rgb = RgbAdjustment.Builder()
                    .setRedScale(red)
                    .setBlueScale(blue)
                    .build()
                effects.add(rgb)
            }
        }
        player.setVideoEffects(effects)
    }

    // تشغيل صوت SatFamily أو أي قناة صوتية ثابتة في المشغل الصوتي المستقل
    fun attachExternalAudio(audioUrl: String, delayMs: Long) {
        if (audioPlayer == null) init()
        exoPlayer?.volume = 0f
        delayAudioProcessor.setDelayMs(delayMs)

        audioPlayer?.stop()
        audioPlayer?.setMediaItem(MediaItem.fromUri(audioUrl))
        audioPlayer?.prepare()
        audioPlayer?.volume = 1f
        audioPlayer?.playWhenReady = true
    }

    fun setAudioDelayMs(delayMs: Long) {
        delayAudioProcessor.setDelayMs(delayMs)
    }

    fun resetToOriginalAudio() {
        audioPlayer?.stop()
        delayAudioProcessor.setDelayMs(0L)
        exoPlayer?.volume = 1f
    }

    fun stopPlayback() {
        audioPlayer?.stop()
        exoPlayer?.stop()
    }

    fun resumePlayback() {
        val url = currentUrl ?: return
        if (exoPlayer?.isPlaying != true) {
            play(url, lastConfig)
        }
    }

    fun getAudioTracks(): List<AudioTrackOption> {
        val groups = exoPlayer?.currentTracks?.groups ?: return emptyList()
        val list = mutableListOf<AudioTrackOption>()
        groups.forEachIndexed { gIdx, group ->
            if (group.type == C.TRACK_TYPE_AUDIO) {
                for (tIdx in 0 until group.length) {
                    val fmt = group.getTrackFormat(tIdx)
                    val label = fmt.label ?: fmt.language ?: "مسار صوتي ${list.size + 1}"
                    list.add(AudioTrackOption(gIdx, tIdx, label, group.isTrackSelected(tIdx)))
                }
            }
        }
        return list
    }

    fun selectAudioTrack(option: AudioTrackOption) {
        val player = exoPlayer ?: return
        audioPlayer?.stop()
        player.volume = 1f
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        val override = TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex)
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(override)
            .build()
    }

    fun getLiveHudInfo(): StreamHudInfo {
        val player = exoPlayer ?: return StreamHudInfo()
        val fmt = player.videoFormat

        val width = fmt?.width ?: 0
        val height = fmt?.height ?: 0
        val qualityLabel = when {
            height >= 2100 || width >= 3800 -> "4K"
            height >= 1400 -> "2K"
            height >= 1000 -> "FHD"
            height >= 700 -> "HD"
            height > 0 -> "SD"
            else -> "--"
        }

        val fpsVal = fmt?.frameRate?.takeIf { it > 0f }?.roundToInt() ?: 0
        val bitrateKbps = (fmt?.bitrate?.takeIf { it > 0 } ?: 0) / 1000
        val dropped = player.videoDecoderCounters?.droppedBufferCount ?: 0

        val ratingText = if (height > 0 || bitrateKbps > 0) {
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
                bitrateKbps >= 6000 -> 1.0
                bitrateKbps >= 3000 -> 0.65
                bitrateKbps >= 1000 -> 0.35
                else -> 0.2
            }
            score += when {
                dropped == 0 -> 0.5
                dropped <= 5 -> 0.25
                else -> 0.0
            }
            "5/${score.roundToInt().coerceIn(1, 5)}"
        } else {
            "--"
        }

        return StreamHudInfo(
            qualityLabel = qualityLabel,
            fps = if (fpsVal > 0) "${fpsVal}fps" else "--",
            bitrateKbps = bitrateKbps,
            ratingText = ratingText
        )
    }

    fun release() {
        audioPlayer?.release()
        exoPlayer?.release()
        audioPlayer = null
        exoPlayer = null
    }
}
