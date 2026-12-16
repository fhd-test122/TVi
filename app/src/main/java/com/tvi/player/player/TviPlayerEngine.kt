package com.tvi.player.player

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.effect.RgbMatrix
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import java.nio.ByteBuffer
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

data class EnhancementConfig(
    val masterEnabled: Boolean = false,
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

// فلتر ألوان ديناميكي يعمل على الـ GPU ويتحدث فورياً على كل إطار بدون إعادة تشغيل القناة
@OptIn(UnstableApi::class)
class LiveColorMatrixEffect : RgbMatrix {
    @Volatile
    var config: EnhancementConfig = EnhancementConfig()

    private val identity = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f
    )

    override fun getMatrix(presentationTimeUs: Long, useHdr: Boolean): FloatArray {
        val cfg = config
        if (!cfg.masterEnabled) return identity

        val contrast = (1.0f + cfg.contrastStep * 0.08f).coerceIn(0.6f, 1.6f)
        val saturation = (1.0f + cfg.saturationStep * 0.14f).coerceIn(0.2f, 2.0f)
        val brightness = (cfg.brightnessStep * 0.05f).coerceIn(-0.3f, 0.3f)
        val redScale = (1.0f + cfg.warmthStep * 0.04f).coerceIn(0.8f, 1.25f)
        val blueScale = (1.0f - cfg.warmthStep * 0.04f).coerceIn(0.8f, 1.25f)

        val invSat = 1f - saturation
        val rw = 0.2126f * invSat
        val gw = 0.7152f * invSat
        val bw = 0.0722f * invSat

        val r0 = (rw + saturation) * contrast * redScale
        val r1 = gw * contrast * redScale
        val r2 = bw * contrast * redScale

        val g0 = rw * contrast
        val g1 = (gw + saturation) * contrast
        val g2 = bw * contrast

        val b0 = rw * contrast * blueScale
        val b1 = gw * contrast * blueScale
        val b2 = (bw + saturation) * contrast * blueScale

        val offset = 0.5f * (1f - contrast) + brightness

        // مصفوفة OpenGL 4x4 (Column-Major)
        return floatArrayOf(
            r0, g0, b0, 0f,
            r1, g1, b1, 0f,
            r2, g2, b2, 0f,
            offset, offset, offset, 1f
        )
    }
}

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
    private val liveColorEffect = LiveColorMatrixEffect()

    private var currentUrl: String? = null
    private var lastConfig: EnhancementConfig = EnhancementConfig()
    private var isEffectPipelineAttached = false

    // عدادات القياس الحقيقي للبيتريت والفريمات
    private val totalBytesTransferred = AtomicLong(0L)
    private var lastSampleTimeMs = 0L
    private var lastSampleBytes = 0L
    private var lastRenderedFrames = 0
    private var measuredBitrateKbps = 0
    private var measuredFps = 0

    private val bitrateListener = object : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
        override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork && bytesTransferred > 0) {
                totalBytesTransferred.addAndGet(bytesTransferred.toLong())
            }
        }
        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
    }

    fun init(userAgent: String = "TVi-Player/1.7") {
        if (exoPlayer != null) return

        val mainHttpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)
            .setTransferListener(bitrateListener)

        val audioHttpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)

        val extractorsFactory = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
            .setConstantBitrateSeekingEnabled(true)

        val mainMediaSourceFactory = DefaultMediaSourceFactory(context, extractorsFactory)
            .setDataSourceFactory(mainHttpFactory)

        val audioMediaSourceFactory = DefaultMediaSourceFactory(context, extractorsFactory)
            .setDataSourceFactory(audioHttpFactory)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(5000, 30000, 2000, 3000)
            .build()

        val mainRenderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)

        exoPlayer = ExoPlayer.Builder(context, mainRenderersFactory)
            .setMediaSourceFactory(mainMediaSourceFactory)
            .setLoadControl(loadControl)
            .build()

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
        }.setEnableDecoderFallback(true)

        audioPlayer = ExoPlayer.Builder(context, audioRenderersFactory)
            .setMediaSourceFactory(audioMediaSourceFactory)
            .setLoadControl(loadControl)
            .build().apply {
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
        liveColorEffect.config = config

        // تصفير عدادات القياس للقناة الجديدة
        lastSampleTimeMs = SystemClock.elapsedRealtime()
        lastSampleBytes = totalBytesTransferred.get()
        lastRenderedFrames = 0
        measuredBitrateKbps = 0
        measuredFps = 0

        audioPlayer?.stop()
        exoPlayer?.volume = 1f

        if (config.masterEnabled && !isEffectPipelineAttached) {
            exoPlayer?.setVideoEffects(listOf(liveColorEffect))
            isEffectPipelineAttached = true
        } else if (!config.masterEnabled && isEffectPipelineAttached) {
            exoPlayer?.setVideoEffects(emptyList())
            isEffectPipelineAttached = false
        }

        exoPlayer?.setMediaItem(MediaItem.fromUri(url))
        exoPlayer?.prepare()
        exoPlayer?.playWhenReady = true
    }

    // تحديث فوري لتعديل الصورة: ينشّط الفلتر مرة واحدة ثم يتغير لحظياً بدون أي إعادة تشغيل
    fun applyPictureAdjustments(config: EnhancementConfig) {
        lastConfig = config
        liveColorEffect.config = config

        val player = exoPlayer ?: return
        if (config.masterEnabled && !isEffectPipelineAttached) {
            isEffectPipelineAttached = true
            player.setVideoEffects(listOf(liveColorEffect))
            val url = currentUrl
            if (url != null) {
                player.stop()
                player.setMediaItem(MediaItem.fromUri(url))
                player.prepare()
                player.playWhenReady = true
            }
        }
    }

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

        // 1. حساب البيتريت والفريمات الحقيقية من البث المباشر
        val nowMs = SystemClock.elapsedRealtime()
        val elapsedMs = nowMs - lastSampleTimeMs
        val currentBytes = totalBytesTransferred.get()
        val currentRenderedFrames = player.videoDecoderCounters?.renderedOutputBufferCount ?: 0

        if (elapsedMs >= 900) {
            val deltaBytes = (currentBytes - lastSampleBytes).coerceAtLeast(0L)
            measuredBitrateKbps = ((deltaBytes * 8L) / elapsedMs).toInt()

            val deltaFrames = (currentRenderedFrames - lastRenderedFrames).coerceAtLeast(0)
            if (deltaFrames > 0) {
                measuredFps = ((deltaFrames * 1000.0) / elapsedMs).roundToInt()
            }

            lastSampleTimeMs = nowMs
            lastSampleBytes = currentBytes
            lastRenderedFrames = currentRenderedFrames
        }

        // 2. قراءة الدقة
        var width = player.videoSize.width
        var height = player.videoSize.height
        var formatFps = player.videoFormat?.frameRate ?: Format.NO_VALUE.toFloat()
        var formatBitrate = player.videoFormat?.bitrate ?: Format.NO_VALUE

        if (width <= 0 || height <= 0) {
            for (group in player.currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_VIDEO && group.isSelected) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSelected(i)) {
                            val f = group.getTrackFormat(i)
                            if (width <= 0 && f.width > 0) width = f.width
                            if (height <= 0 && f.height > 0) height = f.height
                            if (formatFps <= 0f && f.frameRate > 0f) formatFps = f.frameRate
                            if (formatBitrate <= 0 && f.bitrate > 0) formatBitrate = f.bitrate
                        }
                    }
                }
            }
        }

        val qualityLabel = when {
            height >= 2100 || width >= 3800 -> "4K"
            height >= 1400 -> "2K"
            height >= 1000 -> "FHD"
            height >= 700 -> "HD"
            height > 0 -> "SD"
            else -> "--"
        }

        val finalFps = when {
            formatFps > 0f -> formatFps.roundToInt()
            measuredFps > 0 -> measuredFps
            else -> 0
        }

        val finalBitrateKbps = when {
            measuredBitrateKbps > 0 -> measuredBitrateKbps
            formatBitrate > 0 -> formatBitrate / 1000
            else -> 0
        }

        val dropped = player.videoDecoderCounters?.droppedBufferCount ?: 0

        val ratingText = if (height > 0 || finalBitrateKbps > 0) {
            var score = 0.0
            score += when (qualityLabel) {
                "4K" -> 2.0
                "2K" -> 1.75
                "FHD" -> 1.5
                "HD" -> 1.0
                else -> 0.5
            }
            score += when {
                finalFps >= 48 -> 1.5
                finalFps >= 24 -> 0.75
                else -> 0.5
            }
            score += when {
                finalBitrateKbps >= 6000 -> 1.0
                finalBitrateKbps >= 3000 -> 0.65
                finalBitrateKbps >= 1000 -> 0.35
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
            fps = if (finalFps > 0) "${finalFps}fps" else "--",
            bitrateKbps = finalBitrateKbps,
            ratingText = ratingText
        )
    }

    fun release() {
        audioPlayer?.release()
        exoPlayer?.release()
        audioPlayer = null
        exoPlayer = null
        isEffectPipelineAttached = false
    }
}
