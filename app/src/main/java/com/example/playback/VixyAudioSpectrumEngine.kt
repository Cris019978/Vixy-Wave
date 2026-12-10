package com.example.playback

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin real-time PCM frequency & beat analyzer backed by Media3 TeeAudioProcessor.
 *
 * No microphone / RECORD_AUDIO permission required: receives ExoPlayer's decoded audio stream
 * directly, runs a lightweight 256-point Radix-2 FFT on demand when the visualizer polls at 60fps,
 * and exposes smoothed Bass (20-250 Hz), Mid (250-4000 Hz), Treble (4000-16000 Hz), beat impulse,
 * and 32 logarithmic equalizer bands.
 */
object VixyAudioSpectrumEngine {

    const val FFT_SIZE = 256
    const val BAND_COUNT = 32

    data class RawSpectrumAnalysis(
        val bands: FloatArray,
        val bass: Float,
        val mid: Float,
        val treble: Float,
        val overallEnergy: Float
    )

    data class SpectrumSnapshot(
        val bands: FloatArray,
        val bass: Float,
        val mid: Float,
        val treble: Float,
        val beatImpulse: Float,
        val isActive: Boolean
    )

    private val ringBuffer = FloatArray(FFT_SIZE)
    @Volatile
    private var writeCursor = 0
    @Volatile
    private var sampleRateHz = 44100
    @Volatile
    private var channelCount = 2
    @Volatile
    private var encoding = C.ENCODING_PCM_16BIT
    @Volatile
    private var isPlaybackActive = false
    @Volatile
    private var lastAudioPacketMs = 0L

    // Precomputed Hann window + bit-reversal / twiddle tables for zero-allocation FFT
    private val hannWindow = FloatArray(FFT_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))).toFloat()
    }
    private val fftReal = FloatArray(FFT_SIZE)
    private val fftImag = FloatArray(FFT_SIZE)
    private val rawBandsScratch = FloatArray(BAND_COUNT)
    private val snapshotBands = FloatArray(BAND_COUNT)
    private val smoothedBands = FloatArray(BAND_COUNT)

    private var smoothedBass = 0f
    private var smoothedMid = 0f
    private var smoothedTreble = 0f
    private var prevBassEnergy = 0f
    private var beatImpulse = 0f
    private var lastSnapshotUpdateMs = 0L

    // Logarithmic frequency boundaries for 32 musical bands (35 Hz .. 14,500 Hz)
    private val bandFreqEdges = FloatArray(BAND_COUNT + 1) { idx ->
        val minFreq = 35.0
        val maxFreq = 14500.0
        (minFreq * (maxFreq / minFreq).pow(idx.toDouble() / BAND_COUNT.toDouble())).toFloat()
    }

    @OptIn(UnstableApi::class)
    val audioBufferSink: TeeAudioProcessor.AudioBufferSink =
        object : TeeAudioProcessor.AudioBufferSink {
            override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
                this@VixyAudioSpectrumEngine.sampleRateHz = sampleRateHz.coerceAtLeast(8000)
                this@VixyAudioSpectrumEngine.channelCount = channelCount.coerceAtLeast(1)
                this@VixyAudioSpectrumEngine.encoding = encoding
                ringBuffer.fill(0f)
                writeCursor = 0
                prevBassEnergy = 0f
            }

            override fun handleBuffer(buffer: ByteBuffer) {
                val duplicate = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                val channels = channelCount.coerceAtLeast(1)
                when (encoding) {
                    C.ENCODING_PCM_16BIT -> {
                        val bytesPerFrame = channels * 2
                        if (bytesPerFrame <= 0) return
                        val remaining = duplicate.remaining()
                        val frameCount = remaining / bytesPerFrame
                        if (frameCount <= 0) return
                        // Keep ring writes stride-friendly if huge buffer arrives
                        val step = if (frameCount > FFT_SIZE * 2) 2 else 1
                        var cursor = writeCursor
                        var f = 0
                        while (f < frameCount) {
                            val baseOffset = duplicate.position() + f * bytesPerFrame
                            var monoSum = 0f
                            for (c in 0 until channels) {
                                monoSum += duplicate.getShort(baseOffset + c * 2) / 32768f
                            }
                            ringBuffer[cursor and (FFT_SIZE - 1)] = (monoSum / channels).coerceIn(-1f, 1f)
                            cursor++
                            f += step
                        }
                        writeCursor = cursor
                        lastAudioPacketMs = SystemClock.elapsedRealtime()
                    }
                    C.ENCODING_PCM_FLOAT -> {
                        val bytesPerFrame = channels * 4
                        if (bytesPerFrame <= 0) return
                        val remaining = duplicate.remaining()
                        val frameCount = remaining / bytesPerFrame
                        if (frameCount <= 0) return
                        val step = if (frameCount > FFT_SIZE * 2) 2 else 1
                        var cursor = writeCursor
                        var f = 0
                        while (f < frameCount) {
                            val baseOffset = duplicate.position() + f * bytesPerFrame
                            var monoSum = 0f
                            for (c in 0 until channels) {
                                monoSum += duplicate.getFloat(baseOffset + c * 4)
                            }
                            ringBuffer[cursor and (FFT_SIZE - 1)] = (monoSum / channels).coerceIn(-1f, 1f)
                            cursor++
                            f += step
                        }
                        writeCursor = cursor
                        lastAudioPacketMs = SystemClock.elapsedRealtime()
                    }
                }
            }
        }

    fun onPlaybackStateChanged(isPlaying: Boolean) {
        isPlaybackActive = isPlaying
        if (!isPlaying) {
            prevBassEnergy = 0f
        }
    }

    fun reset() {
        ringBuffer.fill(0f)
        smoothedBands.fill(0f)
        snapshotBands.fill(0f)
        smoothedBass = 0f
        smoothedMid = 0f
        smoothedTreble = 0f
        prevBassEnergy = 0f
        beatImpulse = 0f
    }

    /**
     * Thread-safe main-thread poll (60fps friendly). Returns smoothed audio bands,
     * Bass/Mid/Treble intensities, and beat pulse. Decays gracefully to 0 when paused.
     */
    fun readSnapshot(nowMs: Long = SystemClock.elapsedRealtime()): SpectrumSnapshot {
        val dtSec = if (lastSnapshotUpdateMs == 0L) {
            0.016f
        } else {
            ((nowMs - lastSnapshotUpdateMs).coerceIn(4L, 80L)) / 1000f
        }
        lastSnapshotUpdateMs = nowMs

        val streamFresh = (nowMs - lastAudioPacketMs) < 350L
        val active = isPlaybackActive && streamFresh

        if (!active) {
            val decay = (1f - dtSec * 8.5f).coerceIn(0.65f, 0.94f)
            for (i in 0 until BAND_COUNT) {
                smoothedBands[i] *= decay
                if (smoothedBands[i] < 0.002f) smoothedBands[i] = 0f
                snapshotBands[i] = smoothedBands[i]
            }
            smoothedBass *= decay
            smoothedMid *= decay
            smoothedTreble *= decay
            beatImpulse *= decay
            return SpectrumSnapshot(
                bands = snapshotBands,
                bass = smoothedBass,
                mid = smoothedMid,
                treble = smoothedTreble,
                beatImpulse = beatImpulse,
                isActive = isPlaybackActive
            )
        }

        val orderedSamples = FloatArray(FFT_SIZE)
        val cursor = writeCursor
        for (i in 0 until FFT_SIZE) {
            orderedSamples[i] = ringBuffer[(cursor - FFT_SIZE + i) and (FFT_SIZE - 1)]
        }

        val analysis = analyzePcmFrame(orderedSamples, sampleRateHz)

        // Asymmetric envelope follower: fast attack, musical decay
        val attackFactor = (dtSec * 26f).coerceIn(0.22f, 0.78f)
        val decayFactor = (dtSec * 7.5f).coerceIn(0.08f, 0.32f)

        for (i in 0 until BAND_COUNT) {
            val target = analysis.bands[i]
            val current = smoothedBands[i]
            val alpha = if (target > current) attackFactor else decayFactor
            val updated = current + (target - current) * alpha
            smoothedBands[i] = updated.coerceIn(0f, 1f)
            snapshotBands[i] = smoothedBands[i]
        }

        smoothedBass = smoothScalar(smoothedBass, analysis.bass, attackFactor, decayFactor)
        smoothedMid = smoothScalar(smoothedMid, analysis.mid, attackFactor, decayFactor)
        smoothedTreble = smoothScalar(smoothedTreble, analysis.treble, attackFactor, decayFactor)

        // Spectral-flux beat impulse on bass energy spikes
        val bassFlux = (analysis.bass - prevBassEnergy).coerceAtLeast(0f)
        prevBassEnergy = prevBassEnergy * 0.72f + analysis.bass * 0.28f
        val fluxHit = (bassFlux * 2.8f).coerceIn(0f, 1f)
        beatImpulse = if (fluxHit > beatImpulse) {
            beatImpulse + (fluxHit - beatImpulse) * 0.72f
        } else {
            (beatImpulse * (1f - dtSec * 6.2f)).coerceAtLeast(0f)
        }

        return SpectrumSnapshot(
            bands = snapshotBands,
            bass = smoothedBass,
            mid = smoothedMid,
            treble = smoothedTreble,
            beatImpulse = beatImpulse,
            isActive = true
        )
    }

    private fun smoothScalar(current: Float, target: Float, attack: Float, decay: Float): Float {
        val alpha = if (target > current) attack else decay
        return (current + (target - current) * alpha).coerceIn(0f, 1f)
    }

    /**
     * Pure deterministic PCM -> FFT analyzer. Exposed internally for unit tests.
     */
    internal fun analyzePcmFrame(
        samples: FloatArray,
        sampleRateHz: Int
    ): RawSpectrumAnalysis {
        val n = FFT_SIZE
        val safeRate = sampleRateHz.coerceAtLeast(8000)

        for (i in 0 until n) {
            val sample = if (i < samples.size) samples[i] else 0f
            fftReal[i] = sample * hannWindow[i]
            fftImag[i] = 0f
        }

        // In-place bit reversal
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = fftReal[i]
                fftReal[i] = fftReal[j]
                fftReal[j] = tr
            }
        }

        // Radix-2 Cooley-Tukey FFT
        var len = 2
        while (len <= n) {
            val halfLen = len shr 1
            val angleStep = (-2.0 * PI / len.toDouble())
            val wLenR = cos(angleStep).toFloat()
            val wLenI = sin(angleStep).toFloat()
            var start = 0
            while (start < n) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until halfLen) {
                    val evenIdx = start + k
                    val oddIdx = evenIdx + halfLen
                    val uR = fftReal[evenIdx]
                    val uI = fftImag[evenIdx]
                    val vR = fftReal[oddIdx] * wr - fftImag[oddIdx] * wi
                    val vI = fftReal[oddIdx] * wi + fftImag[oddIdx] * wr

                    fftReal[evenIdx] = uR + vR
                    fftImag[evenIdx] = uI + vI
                    fftReal[oddIdx] = uR - vR
                    fftImag[oddIdx] = uI - vI

                    val nextWr = wr * wLenR - wi * wLenI
                    wi = wr * wLenI + wi * wLenR
                    wr = nextWr
                }
                start += len
            }
            len = len shl 1
        }

        val halfN = n / 2
        val binHz = safeRate.toFloat() / n.toFloat()
        val magnitudes = FloatArray(halfN)
        var bassAccum = 0f
        var bassWeight = 0f
        var midAccum = 0f
        var midWeight = 0f
        var trebleAccum = 0f
        var trebleWeight = 0f
        var totalEnergy = 0f

        for (bin in 1 until halfN) {
            val re = fftReal[bin]
            val im = fftImag[bin]
            // Normalize by FFT_SIZE/2 and apply perceptual compression
            val mag = (sqrt(re * re + im * im) / (halfN * 0.45f)).coerceAtLeast(0f)
            val compressed = (ln(1f + mag * 7.5f) / ln(8.5f)).coerceIn(0f, 1.35f)
            magnitudes[bin] = compressed
            totalEnergy += compressed

            val freq = bin * binHz
            when {
                freq in 20f..250f -> {
                    bassAccum += compressed
                    bassWeight += 1f
                }
                freq > 250f && freq <= 4000f -> {
                    // Weight lower-mids slightly higher for vocal/melody clarity
                    midAccum += compressed * 1.08f
                    midWeight += 1f
                }
                freq > 4000f && freq <= 16500f -> {
                    trebleAccum += compressed * 1.18f
                    trebleWeight += 1f
                }
            }
        }

        rawBandsScratch.fill(0f)
        for (bandIdx in 0 until BAND_COUNT) {
            val fLow = bandFreqEdges[bandIdx]
            val fHigh = bandFreqEdges[bandIdx + 1]
            val centerFreq = sqrt(fLow * fHigh)
            val minBin = max(1, (fLow / binHz).toInt())
            val maxBin = min(halfN - 1, max(minBin, (fHigh / binHz).toInt()))

            var peak = 0f
            var sum = 0f
            var count = 0
            for (bin in minBin..maxBin) {
                val m = magnitudes[bin]
                sum += m
                if (m > peak) peak = m
                count++
            }
            val linearInterp = if (count == 0) {
                val exactBin = (centerFreq / binHz).coerceIn(1f, (halfN - 2).toFloat())
                val b0 = exactBin.toInt()
                val frac = exactBin - b0
                magnitudes[b0] * (1f - frac) + magnitudes[b0 + 1] * frac
            } else {
                val avg = sum / count.toFloat()
                peak * 0.65f + avg * 0.35f
            }

            // Slight perceptual HF tilt so cymbals & hi-hats stay crisp vs heavy sub-bass
            val tilt = 0.88f + (bandIdx.toFloat() / BAND_COUNT.toFloat()) * 0.34f
            rawBandsScratch[bandIdx] = (linearInterp * tilt).coerceIn(0f, 1f)
        }

        val bassNorm = if (bassWeight > 0f) (bassAccum / bassWeight).coerceIn(0f, 1f) else 0f
        val midNorm = if (midWeight > 0f) (midAccum / midWeight).coerceIn(0f, 1f) else 0f
        val trebleNorm = if (trebleWeight > 0f) (trebleAccum / trebleWeight).coerceIn(0f, 1f) else 0f
        val overallNorm = (totalEnergy / halfN.toFloat()).coerceIn(0f, 1f)

        return RawSpectrumAnalysis(
            bands = rawBandsScratch.copyOf(),
            bass = bassNorm,
            mid = midNorm,
            treble = trebleNorm,
            overallEnergy = overallNorm
        )
    }
}
