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

class SpectrogramModelTest {

    @Test
    fun nchwPlacesFrequencyOnAxis2AndTimeOnAxis3() {
        // Two frames, three bins. Packed time-major: frame0 = 0,1,2 frame1 = 3,4,5.
        val packed = floatArrayOf(0f, 1f, 2f, 3f, 4f, 5f)
        val nchw = spectrogramToNchw(packed, nFrames = 2, nFreqBins = 3)
        assertEquals(1, nchw.size)
        assertEquals(1, nchw[0].size)
        assertEquals(3, nchw[0][0].size)
        assertArrayEquals(floatArrayOf(0f, 3f), nchw[0][0][0], 0f)
        assertArrayEquals(floatArrayOf(1f, 4f), nchw[0][0][1], 0f)
        assertArrayEquals(floatArrayOf(2f, 5f), nchw[0][0][2], 0f)
    }

    @Test
    fun flattenReadsRank2AndRank3InRowMajorOrder() {
        val rank2 = allocateFloatOutput(intArrayOf(1, 3)) as Array<FloatArray>
        rank2[0][0] = 1f
        rank2[0][1] = 2f
        rank2[0][2] = 3f
        assertArrayEquals(floatArrayOf(1f, 2f, 3f), flattenFloats(rank2), 0f)

        val rank3 = allocateFloatOutput(intArrayOf(1, 2, 2)) as Array<Array<FloatArray>>
        rank3[0][0][0] = 4f
        rank3[0][0][1] = 5f
        rank3[0][1][0] = 6f
        rank3[0][1][1] = 7f
        assertArrayEquals(floatArrayOf(4f, 5f, 6f, 7f), flattenFloats(rank3), 0f)
    }

    @Test
    fun resolveOutputsPrefersSemanticNames() {
        val names = listOf(
            "fmaxe_hz", "presence_prob", "type_prob", "pulse_length_s",
        )
        val shapes = listOf(
            intArrayOf(1, 155),
            intArrayOf(1, 155),
            intArrayOf(1, 4, 155),
            intArrayOf(1, 155),
        )
        val resolved = resolveSpectrogramOutputs(names, shapes, labelCount = 155)
        assertEquals(1, resolved.presenceIndex)
        assertEquals(0, resolved.fmaxeIndex)
        assertEquals(3, resolved.pulseLengthIndex)
        assertEquals(2, resolved.typeProbIndex)
        assertEquals(null, resolved.hetrefLowIndex)
    }

    @Test
    fun resolveOutputsFallsBackToExportOrderWhenUnnamed() {
        val names = listOf("", "", "", "")
        val shapes = listOf(
            intArrayOf(1, 155),
            intArrayOf(1, 155),
            intArrayOf(1, 155),
            intArrayOf(1, 4, 155),
        )
        val resolved = resolveSpectrogramOutputs(names, shapes, labelCount = 155)
        assertEquals(0, resolved.presenceIndex)
        assertEquals(1, resolved.fmaxeIndex)
        assertEquals(2, resolved.pulseLengthIndex)
        assertEquals(3, resolved.typeProbIndex)
    }

    @Test
    fun resolveOutputsLeavesHeadsUnresolvedForTypeHeatmapOnlyGraph() {
        val resolved = resolveSpectrogramOutputs(
            names = listOf("type_probs"),
            shapes = listOf(intArrayOf(1, 4, 227, 497)),
            labelCount = 155,
        )
        assertEquals(null, resolved.presenceIndex)
        assertEquals(null, resolved.fmaxeIndex)
        assertEquals(null, resolved.pulseLengthIndex)
        assertEquals(null, resolved.typeProbIndex)
        assertEquals(null, resolved.hetrefLowIndex)
        assertEquals(null, resolved.hetrefHighIndex)
        assertEquals(null, resolved.hetrefMidIndex)
    }

    @Test
    fun heatmapGraphReadsOnlyCentrePeaksAndLength() {
        val heatmap = intArrayOf(1, 4, 227, 497)
        // litert_torch export names: type_probs, centre_probs, centre_peaks, length_s.
        val resolved = resolveSpectrogramOutputs(
            names = listOf("output_0", "output_1", "output_2", "output_3"),
            shapes = listOf(heatmap, heatmap, heatmap, heatmap),
            labelCount = 155,
        )
        assertEquals(2, resolved.centrePeaksIndex)
        assertEquals(3, resolved.lengthIndex)
        assertEquals(null, resolved.presenceIndex)
        assertEquals(setOf(2, 3), resolved.consumedIndices)
    }

    @Test
    fun heatmapGraphPrefersOutputNamesForCentrePeaksAndLength() {
        val heatmap = intArrayOf(1, 4, 227, 497)
        val resolved = resolveSpectrogramOutputs(
            names = listOf("length_s", "centre_peaks", "type_probs", "centre_probs"),
            shapes = listOf(heatmap, heatmap, heatmap, heatmap),
            labelCount = 155,
        )
        assertEquals(1, resolved.centrePeaksIndex)
        assertEquals(0, resolved.lengthIndex)
        assertEquals(setOf(0, 1), resolved.consumedIndices)
    }

    @Test
    fun hetrefIsShownInKhz() {
        assertEquals("45.2 kHz", formatHetrefKhz(45230f))
    }

    @Test
    fun binCentreIsMidwayThroughItsShareOfTheClip() {
        assertEquals(0.5 / 155.0 * 0.25, binCentreSec(0, 155, 0.25), 0.0)
        assertEquals(123.5 / 155.0 * 0.25, binCentreSec(123, 155, 0.25), 0.0)
    }

    @Test
    fun chirpLabelShowsTimeAndFmaxe() {
        assertEquals("0.124 s  45.2 kHz", formatChirpLabel(0.124496, 45230f))
    }

    @Test
    fun strictPeaksIgnoreEndsTiesPlateausAndTheThreshold() {
        val fmaxe = FloatArray(5) { it * 1000f }
        val silent = FloatArray(5)
        assertEquals(
            listOf(2),
            batFilterNetSpectrogramChirps(
                floatArrayOf(0.9f, 0.1f, 0.4f, 0.1f, 0.9f),
                fmaxe, silent, durationSec = 1.0, threshold = 0.05f,
            ).map { it.binIndex },
        )
        assertEquals(
            emptyList<Int>(),
            batFilterNetSpectrogramChirps(
                floatArrayOf(0f, 0.4f, 0.4f, 0f, 0f),
                fmaxe, silent, durationSec = 1.0, threshold = 0.05f,
            ).map { it.binIndex },
        )
        assertEquals(
            listOf(1),
            batFilterNetSpectrogramChirps(
                floatArrayOf(0f, 0.05f, 0f, 0f, 0f),
                fmaxe, silent, durationSec = 1.0, threshold = 0.05f,
            ).map { it.binIndex },
        )
        assertEquals(
            emptyList<Int>(),
            batFilterNetSpectrogramChirps(
                floatArrayOf(0f, 0.049f, 0f, 0f, 0f),
                fmaxe, silent, durationSec = 1.0, threshold = 0.05f,
            ).map { it.binIndex },
        )
    }

    @Test
    fun strongestClearPeakWinsRegardlessOfPulseOverlap() {
        val nBins = 9
        val presence = FloatArray(nBins)
        presence[1] = 0.2f
        presence[3] = 0.9f
        presence[5] = 0.4f
        val fmaxe = FloatArray(nBins) { 10_000f * (it + 1) }
        val pulses = FloatArray(nBins) { 0.30f }
        val chirps = batFilterNetSpectrogramChirps(presence, fmaxe, pulses, 1.0, 0.05f)
        assertEquals(1, chirps.size)
        assertEquals(3, chirps[0].binIndex)
        assertEquals(3.5 / 9.0, chirps[0].timeSec, 0.0)
        assertEquals(40_000f, chirps[0].hetrefHz, 0f)
        assertEquals(0.9f, chirps[0].presence, 0f)
    }

    @Test
    fun equalPresenceKeepsTheEarlierBin() {
        val nBins = 11
        val presence = FloatArray(nBins)
        presence[4] = 0.5f
        presence[6] = 0.5f
        val fmaxe = FloatArray(nBins) { 10_000f * (it + 1) }
        val pulses = FloatArray(nBins)
        val chirps = batFilterNetSpectrogramChirps(presence, fmaxe, pulses, 1.0, 0.05f)
        assertEquals(listOf(4), chirps.map { it.binIndex })
        assertEquals(50_000f, chirps[0].hetrefHz, 0f)
    }

    @Test
    fun exportOutputOrderFollowsTrailingIndex() {
        // Native indices shuffled; trailing _N matches BatFilterNet export order.
        val names = listOf(
            "output_3",
            "output_0",
            "output_1",
            "output_2",
            "output_4",
            "output_5",
            "output_6",
        )
        assertEquals(listOf(1, 2, 3, 0, 4, 5, 6), sortedExportOutputOrder(names))
        val shapes = listOf(
            intArrayOf(1, 4, 155), // type at native index 0
            intArrayOf(1, 155),
            intArrayOf(1, 155),
            intArrayOf(1, 155),
            intArrayOf(1, 155),
            intArrayOf(1, 155),
            intArrayOf(1, 155),
        )
        val resolved = resolveSpectrogramOutputs(names, shapes, labelCount = 155)
        assertEquals(1, resolved.presenceIndex)
        assertEquals(2, resolved.fmaxeIndex)
        assertEquals(3, resolved.pulseLengthIndex)
        assertEquals(0, resolved.typeProbIndex)
        assertEquals(4, resolved.hetrefLowIndex)
        assertEquals(5, resolved.hetrefHighIndex)
        assertEquals(6, resolved.hetrefMidIndex)
    }

    @Test
    fun hetrefFieldMatchesBatFilterNetTypeRules() {
        assertEquals(HetrefField.Low, hetrefFieldForType("hockeystick"))
        assertEquals(HetrefField.Low, hetrefFieldForType("qcf"))
        assertEquals(HetrefField.High, hetrefFieldForType("staple"))
        assertEquals(HetrefField.Mid, hetrefFieldForType("sigmoid"))
    }

    @Test
    fun hetrefAtBinPicksTypeSelectedSeries() {
        val nBins = 3
        val nTypes = 4
        // Channel-major type probs: staple wins at bin 1.
        val typeProb = FloatArray(nTypes * nBins)
        typeProb[0 * nBins + 1] = 0.1f
        typeProb[1 * nBins + 1] = 0.2f
        typeProb[2 * nBins + 1] = 0.9f
        typeProb[3 * nBins + 1] = 0.3f
        val low = floatArrayOf(11f, 12f, 13f)
        val high = floatArrayOf(21f, 22f, 23f)
        val mid = floatArrayOf(31f, 32f, 33f)
        val fmaxe = floatArrayOf(41f, 42f, 43f)
        assertEquals(
            22f,
            hetrefAtBin(
                bin = 1,
                nBins = nBins,
                nTypes = nTypes,
                typeProb = typeProb,
                hetrefLowHz = low,
                hetrefHighHz = high,
                hetrefMidHz = mid,
                fmaxeHz = fmaxe,
            ),
            0f,
        )
        // No type head → FmaxE fallback.
        assertEquals(
            42f,
            hetrefAtBin(
                bin = 1,
                nBins = nBins,
                nTypes = 0,
                typeProb = FloatArray(0),
                hetrefLowHz = low,
                hetrefHighHz = high,
                hetrefMidHz = mid,
                fmaxeHz = fmaxe,
            ),
            0f,
        )
    }

    @Test
    fun peaksWithinThirtyMsOrHalfAPulseOfEitherEndAreIgnored() {
        val nBins = 250
        val duration = 1.0
        val fmaxe = FloatArray(nBins)

        fun chirpBins(peak: Int, pulseLength: Float): List<Int> {
            val presence = FloatArray(nBins)
            presence[peak] = 0.8f
            val pulses = FloatArray(nBins)
            pulses[peak] = pulseLength
            return batFilterNetSpectrogramChirps(presence, fmaxe, pulses, duration, 0.05f)
                .map { it.binIndex }
        }

        // Centres are (i + 0.5) / 250 seconds. Bin 7 is 30 ms from the start.
        assertEquals(emptyList<Int>(), chirpBins(7, 0f))
        assertEquals(listOf(8), chirpBins(8, 0f))
        assertEquals(emptyList<Int>(), chirpBins(242, 0f))
        assertEquals(listOf(241), chirpBins(241, 0f))

        // Half of 0.125 s is 62.5 ms. Bin 15 is centred at 62 ms; bin 16 at 66 ms.
        assertEquals(emptyList<Int>(), chirpBins(15, 0.125f))
        assertEquals(listOf(16), chirpBins(16, 0.125f))

        val presence = FloatArray(nBins)
        presence[8] = 0.9f
        presence[20] = 0.4f
        val pulses = FloatArray(nBins)
        pulses[8] = 0.10f
        pulses[20] = 0.10f
        assertEquals(
            listOf(20),
            batFilterNetSpectrogramChirps(presence, fmaxe, pulses, duration, 0.05f).map { it.binIndex },
        )
    }
}
