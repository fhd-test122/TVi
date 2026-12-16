package com.tvi.player.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AutoSyncResult(
    val detectedDelayMs: Long,
    val confidenceOutOf10: Int,
    val success: Boolean
)

/**
 * يلتقط طاقة الموجة الصوتية (RMS Energy) كل 50 مللي ثانية أثناء عمل البث
 * دون التأثير على الصوت أو استهلاك المعالج، وذلك لحساب التطابق الزمني بين القناة والمعلق الخارجي.
 */
@OptIn(UnstableApi::class)
class PcmEnergyTapProcessor : BaseAudioProcessor() {
    @Volatile
    var isCapturing: Boolean = false

    private val lock = Any()
    private val energySamples = ArrayList<Float>(400)
    private var sampleRate = 48000
    private var channelCount = 2
    private var windowSampleCount = 2400 // 50ms window
    private var accumSq = 0.0
    private var accumCount = 0

    fun startCapture() {
        synchronized(lock) {
            energySamples.clear()
            accumSq = 0.0
            accumCount = 0
            isCapturing = true
        }
    }

    fun stopAndGetEnvelope(): FloatArray {
        synchronized(lock) {
            isCapturing = false
            return energySamples.toFloatArray()
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        windowSampleCount = (sampleRate * 50) / 1000 // نافذة 50ms
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        if (isCapturing && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            val dup = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val totalShorts = remaining / 2
            var i = 0
            synchronized(lock) {
                while (i + channelCount <= totalShorts) {
                    val sample = dup.short.toDouble() / 32768.0
                    // تخطي باقي القنوات لأخذ عينة أحادية سريعة
                    for (c in 1 until channelCount) {
                        dup.short
                    }
                    accumSq += sample * sample
                    accumCount++
                    if (accumCount >= windowSampleCount) {
                        val rms = sqrt(accumSq / accumCount).toFloat()
                        if (energySamples.size < 1200) {
                            energySamples.add(rms)
                        }
                        accumSq = 0.0
                        accumCount = 0
                    }
                    i += channelCount
                }
            }
        }

        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush() {
        synchronized(lock) {
            accumSq = 0.0
            accumCount = 0
        }
    }
}

object AutoSyncEngine {
    /**
     * يحسب الارتباط المتبادل (Normalized Cross-Correlation) بين موجتي القناة الأساسية والصوت الخارجي
     * للعثور على فارق التأخير الزمني بالمللي ثانية مع مؤشر الثقة من 10.
     */
    fun computeAlignment(mainEnv: FloatArray, extEnv: FloatArray, currentDelayMs: Long): AutoSyncResult {
        if (mainEnv.size < 40 || extEnv.size < 40) {
            return AutoSyncResult(currentDelayMs, 0, false)
        }

        val stepMs = 50L
        val maxLagSteps = minOf(mainEnv.size / 2, extEnv.size / 2, 160) // حتى ±8 ثوانٍ إضافية لكل فحص
        var bestLag = 0
        var bestCorr = -1.0

        for (lag in -maxLagSteps..maxLagSteps) {
            var sumA = 0.0
            var sumB = 0.0
            var count = 0
            for (i in mainEnv.indices) {
                val j = i + lag
                if (j in extEnv.indices) {
                    sumA += mainEnv[i]
                    sumB += extEnv[j]
                    count++
                }
            }
            if (count < 30) continue
            val meanA = sumA / count
            val meanB = sumB / count

            var num = 0.0
            var denA = 0.0
            var denB = 0.0
            for (i in mainEnv.indices) {
                val j = i + lag
                if (j in extEnv.indices) {
                    val da = mainEnv[i] - meanA
                    val db = extEnv[j] - meanB
                    num += da * db
                    denA += da * da
                    denB += db * db
                }
            }
            val denom = sqrt(denA * denB)
            if (denom > 1e-9) {
                val corr = num / denom
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestLag = lag
                }
            }
        }

        val deltaMs = bestLag * stepMs
        val newDelay = (currentDelayMs + deltaMs).coerceIn(0L, 60000L)
        val confidence = (bestCorr.coerceIn(0.0, 1.0) * 10.0).roundToInt().coerceIn(1, 10)
        return AutoSyncResult(
            detectedDelayMs = newDelay,
            confidenceOutOf10 = confidence,
            success = bestCorr > 0.25
        )
    }
}
