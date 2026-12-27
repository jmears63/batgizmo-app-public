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
import kotlin.math.max

/**
 * GenericBatNet (live-system heatmap) specialisation of [SpectrogramModel].
 *
 * Generic spectrogram TFLite behaviour stays on the parent; GenericBatNet-
 * specific behaviour belongs here. Not thread-safe.
 */
class GenericBatNetModel(
    assets: AssetManager,
    descriptor: MlModelDescriptor,
    numThreads: Int = DEFAULT_TFLITE_NUM_THREADS,
) : SpectrogramModel(assets, descriptor, numThreads) {

    /**
     * When PCEN is enabled, preprocess has already applied it. Baseline
     * subtraction and time-axis Gaussian blur stay here when a pack asks
     * for them.
     */
    override fun preprocessSpectrogram(
        values: FloatArray,
        nFrames: Int,
        nFreqBins: Int,
    ): FloatArray {
        val sigmaTime = descriptor.gaussianSigmaTimeBins
        if (!descriptor.subtractNoiseBaseline && sigmaTime <= 0f) {
            return values
        }
        val out = stageTimer.time("copy-spectrogram") { values.copyOf() }
        if (descriptor.subtractNoiseBaseline) {
            stageTimer.time("subtract-band-mean") {
                subtractBandMeanInPlace(out, nFrames, nFreqBins)
            }
        }
        if (sigmaTime > 0f) {
            stageTimer.time("gaussian-blur") {
                gaussianBlurInPlace(out, nFrames, nFreqBins, sigmaTime)
            }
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
        genericBatNetSpectrogramChirps(
            presence, hetrefHz, pulseLengthS, durationSec, threshold,
        )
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
 * Gaussian blur along time, skipped when [sigmaTimeBins] is not positive.
 * [values] is frame-major.
 */
internal fun gaussianBlurInPlace(
    values: FloatArray,
    nFrames: Int,
    nFreqBins: Int,
    sigmaTimeBins: Float,
) {
    require(values.size == nFrames * nFreqBins) {
        "spectrogram size ${values.size} != $nFrames * $nFreqBins"
    }
    require(sigmaTimeBins >= 0f) {
        "gaussian sigma must be >= 0, got $sigmaTimeBins"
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
 * GenericBatNet smart-heterodyne peak: strongest clear presence peak.
 * [hetrefHz] is already type-selected per bin by [SpectrogramModel.predict].
 * Kept package-visible for unit tests.
 */
internal fun genericBatNetSpectrogramChirps(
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
