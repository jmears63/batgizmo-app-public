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
 * Input preprocessing for BatFilterNet against the training code in
 * BatFilterNet/preprocessor (reference values computed with scipy and
 * `pcen.apply_pcen`).
 */
class BatFilterNetPreprocessTest {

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
    fun gaussianBlurMatchesTrainingInBothAxes() {
        val values = blurInput.copyOf()
        gaussianBlurInPlace(values, nFrames = 4, nFreqBins = 5, sigmaFreqBins = 1f, sigmaTimeBins = 1f)
        val expected = floatArrayOf(
            0.535838f, 0.460297f, 0.414988f, 0.373720f, 0.302965f,
            0.569943f, 0.504634f, 0.449741f, 0.409975f, 0.348455f,
            0.585812f, 0.557519f, 0.503176f, 0.421978f, 0.339873f,
            0.647524f, 0.587681f, 0.517067f, 0.417680f, 0.324135f,
        )
        assertArrayEquals(expected, values, 1e-5f)
    }

    @Test
    fun gaussianBlurSkipsAxisWithZeroSigma() {
        val values = blurInput.copyOf()
        gaussianBlurInPlace(values, nFrames = 4, nFreqBins = 5, sigmaFreqBins = 1f, sigmaTimeBins = 0f)
        val expected = floatArrayOf(
            0.454146f, 0.428973f, 0.412592f, 0.325114f, 0.217176f,
            0.739349f, 0.502956f, 0.383406f, 0.471087f, 0.495201f,
            0.382810f, 0.576447f, 0.594897f, 0.410213f, 0.267633f,
            0.762812f, 0.601756f, 0.494077f, 0.416939f, 0.335417f,
        )
        assertArrayEquals(expected, values, 1e-5f)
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
            4.113000f, 4.096148f, 4.103432f,
            1.763448f, 2.048983f, 2.873520f,
            2.021860f, 1.238810f, 1.948525f,
            2.358318f, 2.748841f, 2.022242f,
            1.881349f, 1.526597f, 0.147277f,
            1.358119f, 0.453562f, 1.249750f,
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
