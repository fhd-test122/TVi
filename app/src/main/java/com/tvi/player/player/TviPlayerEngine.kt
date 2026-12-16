package com.tvi.player.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.ArrayDeque
import kotlin.math.roundToInt

data class StreamHudInfo(
    val qualityLabel: String = "--",
    val fps: String = "--",
    val ratingText: String = "--"
)

data class AudioTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val name: String,
    val isSelected: Boolean
)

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
    private val mainPcmTap = PcmEnergyTapProcessor()
    private val extPcmTap = PcmEnergyTapProcessor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentUrl: String? = null
    private var isUserStopped = false

    private var lastSampleTimeMs = 0L
    private var lastRenderedFrames = 0
    private var measuredFps = 0

    // إعادة اتصال تلقائي عند انقطاع السيرفر أو انتهاء الجلسة المؤقتة
    private val reconnectRunnable = Runnable {
        val url = currentUrl
        if (!isUserStopped && url != null && exoPlayer != null) {
            exoPlayer?.setMediaItem(MediaItem.fromUri(url))
            exoPlayer?.prepare()
            exoPlayer?.playWhenReady = true
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            if (!isUserStopped) {
                mainHandler.removeCallbacks(reconnectRunnable)
                mainHandler.postDelayed(reconnectRunnable, 1500)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && !isUserStopped) {
                mainHandler.removeCallbacks(reconnectRunnable)
                mainHandler.postDelayed(reconnectRunnable, 1200)
            }
        }
    }

    fun init(userAgent: String = "TVi-Player/2.1") {
        if (exoPlayer != null) return

        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)

        // إزالة setConstantBitrateSeekingEnabled نهائياً لمنع توقف البث المباشر
        val extractorsFactory = DefaultExtractorsFactory()
            .setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                    DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )

        val mediaSourceFactory = DefaultMediaSourceFactory(context, extractorsFactory)
            .setDataSourceFactory(httpFactory)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(4000, 30000, 1500, 2500)
            .build()

        val mainRenderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(mainPcmTap))
                    .build()
            }
        }.setEnableDecoderFallback(true)

        exoPlayer = ExoPlayer.Builder(context, mainRenderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .build().apply {
                videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                addListener(playerListener)
            }

        val audioRenderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(extPcmTap, delayAudioProcessor))
                    .build()
            }
        }.setEnableDecoderFallback(true)

        audioPlayer = ExoPlayer.Builder(context, audioRenderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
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

    fun play(url: String) {
        if (exoPlayer == null) init()
        isUserStopped = false
        currentUrl = url
        mainHandler.removeCallbacks(reconnectRunnable)

        lastSampleTimeMs = SystemClock.elapsedRealtime()
        lastRenderedFrames = 0
        measuredFps = 0

        audioPlayer?.stop()
        exoPlayer?.volume = 1f

        exoPlayer?.setMediaItem(MediaItem.fromUri(url))
        exoPlayer?.prepare()
        exoPlayer?.playWhenReady = true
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

    // تحليل لمدة 18 ثانية لالتقاط ترددات الملعب بدقة
    suspend fun runAutoSync(currentDelayMs: Long): AutoSyncResult {
        mainPcmTap.startCapture()
        extPcmTap.startCapture()
        delay(18000)
        val mainEnv = mainPcmTap.stopAndGetEnvelope()
        val extEnv = extPcmTap.stopAndGetEnvelope()

        return withContext(Dispatchers.Default) {
            AutoSyncEngine.computeAlignment(mainEnv, extEnv)
        }
    }

    fun resetToOriginalAudio() {
        audioPlayer?.stop()
        delayAudioProcessor.setDelayMs(0L)
        exoPlayer?.volume = 1f
    }

    fun stopPlayback() {
        isUserStopped = true
        mainHandler.removeCallbacks(reconnectRunnable)
        audioPlayer?.stop()
        exoPlayer?.stop()
    }

    fun resumePlayback() {
        val url = currentUrl ?: return
        isUserStopped = false
        if (exoPlayer?.isPlaying != true) {
            play(url)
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

        val nowMs = SystemClock.elapsedRealtime()
        val elapsedMs = nowMs - lastSampleTimeMs
        val currentRenderedFrames = player.videoDecoderCounters?.renderedOutputBufferCount ?: 0

        if (elapsedMs >= 900) {
            val deltaFrames = (currentRenderedFrames - lastRenderedFrames).coerceAtLeast(0)
            if (deltaFrames > 0) {
                measuredFps = ((deltaFrames * 1000.0) / elapsedMs).roundToInt()
            }
            lastSampleTimeMs = nowMs
            lastRenderedFrames = currentRenderedFrames
        }

        var width = player.videoSize.width
        var height = player.videoSize.height
        var formatFps = player.videoFormat?.frameRate ?: Format.NO_VALUE.toFloat()

        if (width <= 0 || height <= 0) {
            for (group in player.currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_VIDEO && group.isSelected) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSelected(i)) {
                            val f = group.getTrackFormat(i)
                            if (width <= 0 && f.width > 0) width = f.width
                            if (height <= 0 && f.height > 0) height = f.height
                            if (formatFps <= 0f && f.frameRate > 0f) formatFps = f.frameRate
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

        val dropped = player.videoDecoderCounters?.droppedBufferCount ?: 0

        val ratingText = if (height > 0) {
            var score = 0.0
            score += when (qualityLabel) {
                "4K" -> 2.5
                "2K" -> 2.2
                "FHD" -> 2.0
                "HD" -> 1.3
                else -> 0.7
            }
            score += when {
                finalFps >= 48 -> 2.0
                finalFps >= 24 -> 1.0
                else -> 0.5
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
            ratingText = ratingText
        )
    }

    fun release() {
        isUserStopped = true
        mainHandler.removeCallbacks(reconnectRunnable)
        exoPlayer?.removeListener(playerListener)
        audioPlayer?.release()
        exoPlayer?.release()
        audioPlayer = null
        exoPlayer = null
    }
}
