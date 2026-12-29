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

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

// librosa.pcen defaults, and the scale BatDetect2 applies before that call.
// BD2 passes sr=sample_rate/10 and leaves hop_length at librosa's default
// of 512. That hop is what sets the smoother.
private const val PCEN_GAIN = 1.0  // Librosa has 0.98. We use 1.0 for simpler/faster maths.
private const val PCEN_BIAS = 2.0
private const val PCEN_POWER = 0.5
// Matches GenericBatNet pcen.PCEN_TIME_CONSTANT_S: ~60 ms of real smoothing at
// 256 kHz with an STFT hop of 256 (it was 2.4 for the hop-128 model).
private const val PCEN_TIME_CONSTANT_S = 1.2
private const val PCEN_EPS = 1e-6
private const val PCEN_LIBROSA_HOP = 512.0
private const val PCEN_SR_DIVISOR = 10.0
private const val PCEN_AUDIO_SCALE = 2147483648.0 // 2**31

/**
 * Scale applied to unnormalized |X| before PCEN. Training takes scipy's
 * `stft` magnitude, which divides by the window sum, then multiplies by
 * 2**31. A periodic Hann window sums to `fftSize / 2`.
 */
internal fun pcenInputScale(fftSize: Int): Double =
    PCEN_AUDIO_SCALE / (fftSize / 2.0)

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
 * exp and ln: a [gain] of 1 uses a reciprocal, and a [power] of 0.5 uses a
 * square root. Both give the same result as the general form.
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
    val agcIsOne = gain == 1.0
    val powerIsSqrt = power == 0.5
    val state = DoubleArray(nFreqBins) { 1.0 }
    for (frame in 0 until nFrames) {
        val base = frame * nFreqBins
        for (bin in 0 until nFreqBins) {
            val scaled = values[base + bin].toDouble() * inputScale
            state[bin] = coeff * scaled + oneMinusB * state[bin]
            // (eps + smoothed) ** -gain
            val agc =
                if (agcIsOne) 1.0 / (PCEN_EPS + state[bin])
                else exp(-gain * ln(PCEN_EPS + state[bin]))
            val ratio = 1.0 + scaled * agc * invBias
            val raised = if (powerIsSqrt) sqrt(ratio) else exp(power * ln(ratio))
            values[base + bin] = (biasPow * (raised - 1.0)).toFloat()
        }
    }
}
