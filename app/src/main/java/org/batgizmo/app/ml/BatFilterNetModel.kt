/*
 * Copyright (c) 2025-2026 John Mears
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.batgizmo.app.ml

import android.content.res.AssetManager
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * BatFilterNet (live-system heatmap) specialisation of [SpectrogramModel].
 *
 * Generic spectrogram TFLite behaviour stays on the parent; BatFilterNet-
 * specific behaviour belongs here. Not thread-safe.
 */
class BatFilterNetModel(
    assets: AssetManager,
    descriptor: MlModelDescriptor,
    numThreads: Int = DEFAULT_TFLITE_NUM_THREADS,
) : SpectrogramModel(assets, descriptor, numThreads) {

    private val pcenCoeff = pcenSmoothCoeff(sampleRateHz.toFloat())

    /**
     * Scale applied to the unnormalized |X| before PCEN. Training takes
     * scipy's `stft` magnitude, which divides by the window sum, then
     * multiplies by 2**31. A periodic Hann window sums to `fftSize / 2`.
     */
    private val pcenInputScale: Double =
        PCEN_AUDIO_SCALE / (requireNotNull(descriptor.stft).fftSize / 2.0)

    /**
     * Same order as training: PCEN, per-band baseline subtraction, then the
     * Gaussian blur.
     */
    override fun preprocessSpectrogram(
        values: FloatArray,
        nFrames: Int,
        nFreqBins: Int,
    ): FloatArray {
        val sigmaFreq = descriptor.gaussianSigmaFreqBins
        val sigmaTime = descriptor.gaussianSigmaTimeBins
        if (!descriptor.pcen && !descriptor.subtractNoiseBaseline &&
            sigmaFreq <= 0f && sigmaTime <= 0f
        ) {
            return values
        }
        // When PCEN is on, the shared STFT already emits unnormalized |X|.
        val out = stageTimer.time("preprocess-copy") { values.copyOf() }
        if (descriptor.pcen) {
            stageTimer.time("pcen") {
                pcenMagnitudeInPlace(out, nFrames, nFreqBins, pcenCoeff, pcenInputScale)
            }
        }
        if (descriptor.subtractNoiseBaseline) {
            stageTimer.time("baseline") {
                subtractBandMeanInPlace(out, nFrames, nFreqBins)
            }
        }
        stageTimer.time("blur") {
            gaussianBlurInPlace(out, nFrames, nFreqBins, sigmaFreq, sigmaTime)
        }
        return out
    }

    /**
     * The single strongest presence peak in the window, for smart heterodyne.
     *
     * Bin i is centred at `(i + 0.5) / nBins * durationSec`. A candidate is an
     * interior bin whose presence is at least [threshold] and strictly greater
     * than both neighbours. A peak is ignored when its centre is within 30 ms
     * of either end of the clip, or within half its pulse length of either end.
     * Among the remaining candidates, the highest presence wins, and the
     * earlier bin when those are equal.
     */
    override fun spectrogramChirps(
        presence: FloatArray,
        hetrefHz: FloatArray,
        pulseLengthS: FloatArray,
        durationSec: Double,
        threshold: Float,
    ): List<SpectrogramChirp> =
        batFilterNetSpectrogramChirps(
            presence, hetrefHz, pulseLengthS, durationSec, threshold,
        )
}

// librosa.pcen defaults, and the scale BatDetect2 applies before that call.
// BD2 passes sr=sample_rate/10 and leaves hop_length at librosa's default
// of 512. That hop is what sets the smoother.
private const val PCEN_GAIN = 0.98
private const val PCEN_BIAS = 2.0
private const val PCEN_POWER = 0.5
private const val PCEN_TIME_CONSTANT_S = 0.400
private const val PCEN_EPS = 1e-6
private const val PCEN_LIBROSA_HOP = 512.0
private const val PCEN_SR_DIVISOR = 10.0
private const val PCEN_AUDIO_SCALE = 2147483648.0 // 2**31

/**
 * IIR coefficient b for BD2's librosa.pcen call at this sample rate.
 *
 * librosa derives b from time_constant * sr / hop_length. BD2 passes
 * sr = sample_rate / 10 and leaves hop_length at 512.
 */
internal fun pcenSmoothCoeff(sampleRateHz: Float): Float {
    val tFrames =
        PCEN_TIME_CONSTANT_S * (sampleRateHz / PCEN_SR_DIVISOR) / PCEN_LIBROSA_HOP
    return (
        (sqrt(1.0 + 4.0 * tFrames * tFrames) - 1.0) /
            (2.0 * tFrames * tFrames)
        ).toFloat()
}

/**
 * Own PCEN of a magnitude spectrogram (librosa.pcen formula).
 *
 * [values] is frame-major (`frame * nFreqBins + bin`), non-negative
 * unnormalized |STFT| from the native STFT PCEN path. Multiplies by
 * [inputScale] (default 2**31), then applies [gain], bias, [power], and eps
 * (librosa's defaults). The smoother starts from librosa's unit-step state of 1.
 *
 * The automatic gain control is `(eps + smoothed) ** -gain`, and the output is
 * `bias**power * ((1 + x * agc / bias) ** power - 1)`. Two cases avoid
 * exp and ln: a [gain] of 0.5 uses a reciprocal square root, and a [power] of
 * 0.5 uses a square root. Both give the same result as the general form.
 */
internal fun pcenMagnitudeInPlace(
    values: FloatArray,
    nFrames: Int,
    nFreqBins: Int,
    coeff: Float,
    inputScale: Double = PCEN_AUDIO_SCALE,
    gain: Double = PCEN_GAIN,
    power: Double = PCEN_POWER,
) {
    require(values.size == nFrames * nFreqBins) {
        "spectrogram size ${values.size} != $nFrames * $nFreqBins"
    }
    if (nFrames == 0) return
    val oneMinusB = 1.0 - coeff
    val biasPow = PCEN_BIAS.pow(power)
    val invBias = 1.0 / PCEN_BIAS
    val agcIsRsqrt = gain == 0.5
    val powerIsSqrt = power == 0.5
    val state = DoubleArray(nFreqBins) { 1.0 }
    for (frame in 0 until nFrames) {
        val base = frame * nFreqBins
        for (bin in 0 until nFreqBins) {
            val scaled = values[base + bin].toDouble() * inputScale
            state[bin] = coeff * scaled + oneMinusB * state[bin]
            // (eps + smoothed) ** -gain
            val agc =
                if (agcIsRsqrt) 1.0 / sqrt(PCEN_EPS + state[bin])
                else exp(-gain * ln(PCEN_EPS + state[bin]))
            val ratio = 1.0 + scaled * agc * invBias
            val raised = if (powerIsSqrt) sqrt(ratio) else exp(power * ln(ratio))
            values[base + bin] = (biasPow * (raised - 1.0)).toFloat()
        }
    }
}

/**
 * Subtract each frequency band's mean over time, then clip at zero.
 *
 * BatDetect2's denoise_spec_avg. [values] is frame-major.
 */
internal fun subtractBandMeanInPlace(
    values: FloatArray,
    nFrames: Int,
    nFreqBins: Int,
) {
    require(values.size == nFrames * nFreqBins) {
        "spectrogram size ${values.size} != $nFrames * $nFreqBins"
    }
    if (nFrames == 0) return
    for (bin in 0 until nFreqBins) {
        var sum = 0.0
        for (frame in 0 until nFrames) {
            sum += values[frame * nFreqBins + bin]
        }
        val mean = (sum / nFrames).toFloat()
        for (frame in 0 until nFrames) {
            val i = frame * nFreqBins + bin
            values[i] = max(0f, values[i] - mean)
        }
    }
}

// scipy.ndimage.gaussian_filter1d default: kernel radius is int(4 * sigma + 0.5).
private const val GAUSSIAN_TRUNCATE = 4.0

/** Normalized Gaussian kernel as built by scipy.ndimage.gaussian_filter1d. */
internal fun gaussianKernel(sigma: Double): DoubleArray {
    require(sigma > 0.0) { "sigma $sigma must be > 0" }
    val radius = (GAUSSIAN_TRUNCATE * sigma + 0.5).toInt()
    val kernel = DoubleArray(2 * radius + 1) {
        val x = (it - radius).toDouble()
        exp(-0.5 * x * x / (sigma * sigma))
    }
    val sum = kernel.sum()
    for (i in kernel.indices) kernel[i] /= sum
    return kernel
}

/**
 * Index into a line of [n] samples under scipy's `reflect` mode, where the
 * edge sample repeats: `d c b a | a b c d | d c b a`.
 */
private fun reflectIndex(i: Int, n: Int): Int {
    val period = 2 * n
    val m = ((i % period) + period) % period
    return if (m < n) m else period - 1 - m
}

/**
 * Convolve each line of [values] with [kernel], reflecting at the ends.
 * Line `l` starts at `l * lineStep`; its samples are [elementStep] apart.
 */
private fun blurLinesInPlace(
    values: FloatArray,
    kernel: DoubleArray,
    lineCount: Int,
    lineLength: Int,
    lineStep: Int,
    elementStep: Int,
) {
    val radius = kernel.size / 2
    val line = DoubleArray(lineLength)
    for (l in 0 until lineCount) {
        val start = l * lineStep
        for (i in 0 until lineLength) line[i] = values[start + i * elementStep].toDouble()
        for (i in 0 until lineLength) {
            var acc = 0.0
            for (k in kernel.indices) {
                acc += kernel[k] * line[reflectIndex(i + k - radius, lineLength)]
            }
            values[start + i * elementStep] = acc.toFloat()
        }
    }
}

/**
 * Separable Gaussian blur, matching training's `apply_anisotropic_gaussian`:
 * [sigmaFreqBins] along frequency, then [sigmaTimeBins] along time, each
 * skipped when not positive. [values] is frame-major.
 */
internal fun gaussianBlurInPlace(
    values: FloatArray,
    nFrames: Int,
    nFreqBins: Int,
    sigmaFreqBins: Float,
    sigmaTimeBins: Float,
) {
    require(values.size == nFrames * nFreqBins) {
        "spectrogram size ${values.size} != $nFrames * $nFreqBins"
    }
    require(sigmaFreqBins >= 0f && sigmaTimeBins >= 0f) {
        "gaussian sigmas must be >= 0, got $sigmaFreqBins, $sigmaTimeBins"
    }
    if (sigmaFreqBins > 0f) {
        blurLinesInPlace(
            values, gaussianKernel(sigmaFreqBins.toDouble()),
            lineCount = nFrames, lineLength = nFreqBins,
            lineStep = nFreqBins, elementStep = 1,
        )
    }
    if (sigmaTimeBins > 0f) {
        blurLinesInPlace(
            values, gaussianKernel(sigmaTimeBins.toDouble()),
            lineCount = nFreqBins, lineLength = nFrames,
            lineStep = 1, elementStep = nFreqBins,
        )
    }
}

/**
 * Peaks this close to either end of the clip are dropped. A longer pulse
 * widens the margin to half its length.
 */
private const val WINDOW_EDGE_MARGIN_SEC = 0.030

/** Half of a pulse length in seconds. A negative length counts as zero. */
private fun pulseHalfSec(pulseLengthS: Float): Double {
    val length = pulseLengthS.toDouble()
    return 0.5 * if (length > 0.0) length else 0.0
}

/**
 * True when [centreSec] is within [WINDOW_EDGE_MARGIN_SEC], or within
 * [halfSec], of either end of a clip of [durationSec] seconds.
 */
private fun centreNearWindowEdge(
    centreSec: Double,
    halfSec: Double,
    durationSec: Double,
): Boolean {
    val margin = maxOf(WINDOW_EDGE_MARGIN_SEC, halfSec)
    return centreSec <= margin || centreSec >= durationSec - margin
}

/**
 * BatFilterNet smart-heterodyne peak: strongest clear presence peak.
 * [hetrefHz] is already type-selected per bin by [SpectrogramModel.predict].
 * Kept package-visible for unit tests.
 */
internal fun batFilterNetSpectrogramChirps(
    presence: FloatArray,
    hetrefHz: FloatArray,
    pulseLengthS: FloatArray,
    durationSec: Double,
    threshold: Float,
): List<SpectrogramChirp> {
    val nBins = presence.size
    require(hetrefHz.size == nBins && pulseLengthS.size == nBins) {
        "presence $nBins, hetref ${hetrefHz.size}, pulse ${pulseLengthS.size}"
    }
    require(durationSec > 0.0) { "clip duration must be > 0" }
    if (nBins < 3) return emptyList()

    var bestBin = -1
    var bestPresence = Float.NEGATIVE_INFINITY
    for (i in 1 until nBins - 1) {
        val p = presence[i]
        if (p < threshold || presence[i - 1] >= p || presence[i + 1] >= p) continue
        val centre = binCentreSec(i, nBins, durationSec)
        if (centreNearWindowEdge(centre, pulseHalfSec(pulseLengthS[i]), durationSec)) continue
        if (p > bestPresence || (p == bestPresence && (bestBin < 0 || i < bestBin))) {
            bestPresence = p
            bestBin = i
        }
    }
    if (bestBin < 0) return emptyList()
    return listOf(
        SpectrogramChirp(
            bestBin,
            binCentreSec(bestBin, nBins, durationSec),
            presence[bestBin],
            hetrefHz[bestBin],
        ),
    )
}
