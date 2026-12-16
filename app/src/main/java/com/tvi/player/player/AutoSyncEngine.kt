package com.tvi.player.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class AutoSyncResult(
    val detectedDelayMs: Long,
    val confidenceOutOf10: Int,
    val success: Boolean
)

/**
 * يلتقط طاقة الترددات المنخفضة (أقل من ~220Hz: هدير الملعب وضربات الكرة)
 * لعزل صوت المعلقين، ويعمل بدون أقفال (Lock-Free) لمنع أي توقف في البث.
 */
@OptIn(UnstableApi::class)
class PcmEnergyTapProcessor : BaseAudioProcessor() {
    private val capturing = AtomicBoolean(false)
    private val writeIndex = AtomicInteger(0)
    private val maxSamples = 600 // حتى 30 ثانية (50ms لكل عينة)
    private val buffer = FloatArray(maxSamples)

    private var sampleRate = 48000
    private var channelCount = 2
    private var windowSampleCount = 2400
    private var accumSq = 0.0
    private var accumCount = 0

    // فلتر IIR Low-Pass بسيط لعزل صوت المعلق والاحتفاظ بصدى الملعب والجمهور
    private var lpState = 0.0
    private var lpAlpha = 0.028

    fun startCapture() {
        writeIndex.set(0)
        accumSq = 0.0
        accumCount = 0
        lpState = 0.0
        capturing.set(true)
    }

    fun stopAndGetEnvelope(): FloatArray {
        capturing.set(false)
        val count = writeIndex.get().coerceAtMost(maxSamples)
        return buffer.copyOf(count)
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        sampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        channelCount = inputAudioFormat.channelCount.coerceAtLeast(1)
        windowSampleCount = (sampleRate * 50) / 1000 // نافذة 50ms
        // تردد قطع تقريبي 220Hz
        val rc = 1.0 / (2.0 * Math.PI * 220.0)
        val dt = 1.0 / sampleRate.toDouble()
        lpAlpha = dt / (rc + dt)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        if (capturing.get() && inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            val dup = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val totalShorts = remaining / 2
            var i = 0
            while (i + channelCount <= totalShorts) {
                val raw = dup.short.toDouble() / 32768.0
                for (c in 1 until channelCount) {
                    dup.short
                }
                // تطبيق فلتر الترددات المنخفضة
                lpState += lpAlpha * (raw - lpState)
                accumSq += lpState * lpState
                accumCount++

                if (accumCount >= windowSampleCount) {
                    val rms = sqrt(accumSq / accumCount).toFloat()
                    val idx = writeIndex.get()
                    if (idx < maxSamples) {
                        buffer[idx] = rms
                        writeIndex.incrementAndGet()
                    }
                    accumSq = 0.0
                    accumCount = 0
                }
                i += channelCount
            }
        }

        val out = replaceOutputBuffer(remaining)
        out.put(inputBuffer)
        out.flip()
    }

    override fun onFlush() {
        accumSq = 0.0
        accumCount = 0
        lpState = 0.0
    }
}

object AutoSyncEngine {
    /**
     * يحسب التطابق الزمني باستخدام مشتقة الطاقة (Onset Flux) على ترددات الملعب
     * لإيجاد الفارق الزمني الحقيقي بين القناة الأساسية والصوت الخارجي الخام.
     */
    fun computeAlignment(mainEnv: FloatArray, extEnv: FloatArray): AutoSyncResult {
        if (mainEnv.size < 60 || extEnv.size < 60) {
            return AutoSyncResult(0L, 0, false)
        }

        // تحويل الموجة إلى تغيرات الطاقة (القمم والانفجارات الصوتية في الملعب)
        val mainFlux = FloatArray(mainEnv.size - 1) { i -> abs(mainEnv[i + 1] - mainEnv[i]) }
        val extFlux = FloatArray(extEnv.size - 1) { i -> abs(extEnv[i + 1] - extEnv[i]) }

        val stepMs = 50L
        // البحث حتى ±14 ثانية
        val maxLagSteps = minOf(mainFlux.size - 40, extFlux.size - 40, 280)
        var bestLag = 0
        var bestCorr = -1.0

        for (lag in -maxLagSteps..maxLagSteps) {
            var sumA = 0.0
            var sumB = 0.0
            var count = 0
            for (i in mainFlux.indices) {
                val j = i + lag
                if (j in extFlux.indices) {
                    sumA += mainFlux[i]
                    sumB += extFlux[j]
                    count++
                }
            }
            if (count < 40) continue
            val meanA = sumA / count
            val meanB = sumB / count

            var num = 0.0
            var denA = 0.0
            var denB = 0.0
            for (i in mainFlux.indices) {
                val j = i + lag
                if (j in extFlux.indices) {
                    val da = mainFlux[i] - meanA
                    val db = extFlux[j] - meanB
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

        // إذا كان bestLag سالباً فهذا يعني أن الصوت الخارجي يسبق الفيديو بـ (-bestLag * 50ms)
        val neededDelayMs = (-bestLag * stepMs).coerceIn(0L, 60000L)
        val confidence = (bestCorr.coerceIn(0.0, 1.0) * 10.0).roundToInt().coerceIn(1, 10)

        return AutoSyncResult(
            detectedDelayMs = neededDelayMs,
            confidenceOutOf10 = confidence,
            success = bestCorr > 0.20
        )
    }
}
