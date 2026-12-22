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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/**
 * Input preprocessing for GenericBatNet against the training code in
 * GenericBatNet/preprocessor (reference values computed with scipy and
 * `pcen.apply_pcen`).
 */
class GenericBatNetPreprocessTest {

    // 5 frequency rows × 4 time columns, packed frame-major.
    private val blurInput = floatArrayOf(
        0.512f, 0.312f, 0.550f, 0.330f, 0.134f,
        0.950f, 0.423f, 0.028f, 0.788f, 0.403f,
        0.144f, 0.828f, 0.754f, 0.303f, 0.203f,
        0.949f, 0.409f, 0.538f, 0.453f, 0.262f,
    )

    @Test
    fun gaussianKernelMatchesScipyForSigmaOne() {
        val kernel = gaussianKernel(1.0)
        // Radius int(4 * 1 + 0.5) = 4.
        assertEquals(9, kernel.size)
        assertEquals(1.0, kernel.sum(), 1e-12)
        assertEquals(0.39894346935609776, kernel[4], 1e-12)
        assertEquals(0.00013383062461474175, kernel[0], 1e-12)
    }

    @Test
    fun gaussianBlurMatchesTrainingAlongTime() {
        val values = blurInput.copyOf()
        gaussianBlurInPlace(values, nFrames = 4, nFreqBins = 5, sigmaTimeBins = 1f)
        val expected = floatArrayOf(
            0.622186f, 0.375454f, 0.407369f, 0.464551f, 0.218247f,
            0.625065f, 0.487437f, 0.388154f, 0.515391f, 0.266701f,
            0.598994f, 0.575739f, 0.502288f, 0.466458f, 0.264878f,
            0.708755f, 0.533370f, 0.572189f, 0.427599f, 0.252174f,
        )
        assertArrayEquals(expected, values, 1e-5f)
    }

    @Test
    fun gaussianBlurSkipsZeroSigma() {
        val values = blurInput.copyOf()
        gaussianBlurInPlace(values, nFrames = 4, nFreqBins = 5, sigmaTimeBins = 0f)
        assertArrayEquals(blurInput, values, 0f)
    }

    @Test
    fun pcenOfUnnormalizedMagnitudeMatchesTrainingWithWindowSumScale() {
        // 3 frequency rows × 6 time columns, frame-major unnormalized |X|.
        val values = floatArrayOf(
            37.52f, 27.06f, 31.17f,
            14.02f, 13.84f, 38.83f,
            24.26f, 8.03f, 30.65f,
            49.04f, 48.5f, 45.86f,
            48.08f, 25.8f, 1.98f,
            36.24f, 5.79f, 26.43f,
        )
        // Training divides |X| by the Hann window sum, 512 / 2.
        val inputScale = 2147483648.0 / (512 / 2.0)
        pcenMagnitudeInPlace(values, 6, 3, pcenSmoothCoeff(256_000f), inputScale)
        val expected = floatArrayOf(
            11.389338f, 11.348073f, 11.365910f,
            5.411719f, 6.147981f, 8.244118f,
            6.006424f, 3.972859f, 5.845791f,
            6.823567f, 7.803459f, 5.979967f,
            5.589900f, 4.686006f, 0.650316f,
            4.203989f, 1.685614f, 3.860470f,
        )
        assertArrayEquals(expected, values, 1e-4f)
    }

    /** librosa.pcen with exp/ln throughout, as the formula is written. */
    private fun referencePcen(
        values: FloatArray,
        nFrames: Int,
        nFreqBins: Int,
        coeff: Float,
        inputScale: Double,
        gain: Double,
        power: Double,
    ): FloatArray {
        val eps = 1e-6
        val bias = 2.0
        val state = DoubleArray(nFreqBins) { 1.0 }
        val out = FloatArray(values.size)
        for (frame in 0 until nFrames) {
            for (bin in 0 until nFreqBins) {
                val i = frame * nFreqBins + bin
                val x = values[i].toDouble() * inputScale
                state[bin] = coeff * x + (1.0 - coeff) * state[bin]
                val agc = exp(-gain * (ln(eps) + ln(1.0 + state[bin] / eps)))
                out[i] = (
                    bias.pow(power) * (exp(power * ln(1.0 + x * agc / bias)) - 1.0)
                    ).toFloat()
            }
        }
        return out
    }

    @Test
    fun pcenFastPathsMatchTheGeneralFormula() {
        val input = floatArrayOf(
            37.52f, 27.06f, 31.17f,
            14.02f, 13.84f, 38.83f,
            24.26f, 8.03f, 30.65f,
            49.04f, 48.5f, 45.86f,
            48.08f, 25.8f, 1.98f,
            36.24f, 5.79f, 26.43f,
        )
        val coeff = pcenSmoothCoeff(256_000f)
        val scale = 2147483648.0 / 256.0
        // Gain 0.5 takes the reciprocal square root, power 0.5 the square root.
        for (gain in listOf(0.5, 0.98)) {
            for (power in listOf(0.5, 0.7)) {
                val values = input.copyOf()
                pcenMagnitudeInPlace(values, 6, 3, coeff, scale, gain, power)
                assertArrayEquals(
                    "gain $gain power $power",
                    referencePcen(input, 6, 3, coeff, scale, gain, power),
                    values,
                    1e-4f,
                )
            }
        }
    }
}
