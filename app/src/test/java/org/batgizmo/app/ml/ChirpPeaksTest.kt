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

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Peak extraction from the exported temporal profiles, against the
 * GenericBatNet grid (hop 256, FFT 512, 256 kHz, 227 rows from bin 30,
 * 249 columns).
 */
class ChirpPeaksTest {

    private val nTypes = 4
    private val nTime = 249

    private fun emptyProfiles() = FloatArray(3 * nTypes * nTime)

    private fun FloatArray.put(
        type: Int,
        column: Int,
        confidence: Float,
        frequencyHz: Float = 40_000f,
        lengthS: Float = 0f,
    ) {
        this[type * nTime + column] = confidence
        this[(nTypes + type) * nTime + column] = frequencyHz / PROFILE_KHZ_TO_HZ
        this[(2 * nTypes + type) * nTime + column] = lengthS
    }

    private fun extract(
        profiles: FloatArray,
        maxCount: Int = PEAK_MAX_COUNT,
        minConfidence: Float = PEAK_MIN_CONFIDENCE,
        edgeMarginS: Double = PEAK_EDGE_MARGIN_S,
        nmsKernel: Int = PEAK_NMS_KERNEL,
    ) = extractChirpPeaks(
        profiles, nTypes, nTime,
        hopSamples = 256, fftSize = 512, sampleRateHz = 256_000,
        minConfidence = minConfidence,
        maxCount = maxCount,
        edgeMarginS = edgeMarginS,
        nmsKernel = nmsKernel,
    )

    @Test
    fun gridMatchesTraining() {
        // Row i is bin 30 + i of a 512-point FFT at 256 kHz: 500 Hz per bin.
        assertEquals(15_000f, heatmapRowFrequencyHz(0, 30, 512, 256_000), 0f)
        assertEquals(128_000f, heatmapRowFrequencyHz(226, 30, 512, 256_000), 0f)
        // Column j is centred at (j + 0.5) hops; 256 samples is 1 ms.
        assertEquals(0.0005, heatmapColumnTimeS(0, 256, 256_000), 1e-12)
        assertEquals(0.1005, heatmapColumnTimeS(100, 256, 256_000), 1e-12)
        // ((249 - 1) * 256 + 512) / 256000 is the whole 64000-sample clip.
        assertEquals(0.25, heatmapDurationS(249, 256, 512, 256_000), 1e-12)
    }

    @Test
    fun peakCarriesTypeFrequencyAndTime() {
        val profiles = emptyProfiles()
        profiles.put(
            type = 1, column = 100, confidence = 0.6f,
            frequencyHz = 16_000f, lengthS = 0.004f,
        )
        val peaks = extract(profiles)
        assertEquals(1, peaks.size)
        val peak = peaks[0]
        assertEquals(1, peak.typeIndex)
        assertEquals(16_000f, peak.frequencyHz, 0f)
        assertEquals(100, peak.column)
        assertEquals(0.1005, peak.timeS, 1e-12)
        assertEquals(0.6f, peak.confidence, 0f)
        assertEquals(0.004f, peak.lengthS, 0f)
        assertEquals(0.1005 - 0.002, peak.startS, 1e-9)
        assertEquals(0.1005 + 0.002, peak.endS, 1e-9)
    }

    @Test
    fun lengthAndFrequencyAreReadFromTheSameTypeAndColumn() {
        val profiles = emptyProfiles()
        profiles.put(0, 75, 0.4f, frequencyHz = 22_000f, lengthS = 0.002f)
        profiles.put(3, 150, 0.5f, frequencyHz = 55_000f, lengthS = 0.007f)
        val peaks = extract(profiles)
        assertEquals(listOf(0.002f, 0.007f), peaks.map { it.lengthS })
        assertEquals(listOf(22_000f, 55_000f), peaks.map { it.frequencyHz })
    }

    @Test
    fun noPeaksGivesEmptyList() {
        assertEquals(emptyList<ChirpPeak>(), extract(emptyProfiles()))
    }

    @Test
    fun temporalNmsKeepsOnlyWindowMaxima() {
        val profiles = emptyProfiles()
        // Kernel 5: column 102 is inside the window of column 100.
        profiles.put(0, 100, 0.5f)
        profiles.put(0, 102, 0.6f)
        assertEquals(listOf(102), extract(profiles).map { it.column })
    }

    @Test
    fun nmsKernelFromMetadataSetsTheWindowWidth() {
        val profiles = emptyProfiles()
        // Three columns apart: inside a 7-column window, outside a 5-column one.
        profiles.put(0, 100, 0.5f)
        profiles.put(0, 103, 0.6f)
        assertEquals(listOf(100, 103), extract(profiles, nmsKernel = 5).map { it.column })
        assertEquals(listOf(103), extract(profiles, nmsKernel = 7).map { it.column })
    }

    @Test
    fun plateauTiesAllSurviveNms() {
        val profiles = emptyProfiles()
        profiles.put(0, 100, 0.5f)
        profiles.put(0, 101, 0.5f)
        assertEquals(listOf(100, 101), extract(profiles).map { it.column })
    }

    @Test
    fun confidenceMustExceedTheThreshold() {
        val profiles = emptyProfiles()
        profiles.put(0, 100, PEAK_MIN_CONFIDENCE)
        profiles.put(0, 150, PEAK_MIN_CONFIDENCE + 0.01f)
        assertEquals(listOf(150), extract(profiles).map { it.column })
    }

    @Test
    fun keepsTenMostConfidentInTimeOrder() {
        val profiles = emptyProfiles()
        // Twelve interior peaks, confidence rising with column; the two
        // weakest (columns 50 and 55) are cut.
        for (i in 0 until 12) {
            profiles.put(0, 50 + 5 * i, 0.2f + 0.05f * i)
        }
        val peaks = extract(profiles)
        assertEquals(10, peaks.size)
        assertEquals((2 until 12).map { 50 + 5 * it }, peaks.map { it.column })
    }

    @Test
    fun equalConfidenceKeepsEarlierTimeThenLowerFrequency() {
        val profiles = emptyProfiles()
        profiles.put(0, 150, 0.5f)
        profiles.put(0, 100, 0.5f)
        assertEquals(listOf(100), extract(profiles, maxCount = 1).map { it.column })

        val sameTime = emptyProfiles()
        sameTime.put(0, 100, 0.5f, frequencyHz = 60_000f)
        sameTime.put(2, 100, 0.5f, frequencyHz = 20_000f)
        assertEquals(listOf(20_000f), extract(sameTime, maxCount = 1).map { it.frequencyHz })
    }

    @Test
    fun dropsPeaksWithin25MsOfEitherEnd() {
        // 25 ms is 25 columns at 1 ms. Column 24 is at 24.5 ms, column 25
        // at 25.5 ms. Isolated so temporal NMS does not merge the pair.
        val startEdge = emptyProfiles()
        startEdge.put(0, 24, 0.9f)
        assertEquals(emptyList<Int>(), extract(startEdge).map { it.column })
        val startInterior = emptyProfiles()
        startInterior.put(0, 25, 0.8f)
        assertEquals(listOf(25), extract(startInterior).map { it.column })
        // The clip ends at 250 ms; the cut is 225 ms. Column 224 is at
        // 224.5 ms, column 225 at 225.5 ms.
        val endInterior = emptyProfiles()
        endInterior.put(0, 224, 0.7f)
        assertEquals(listOf(224), extract(endInterior).map { it.column })
        val endEdge = emptyProfiles()
        endEdge.put(0, 225, 0.6f)
        assertEquals(emptyList<Int>(), extract(endEdge).map { it.column })
    }

    @Test
    fun overlappingPeakIsDroppedInFavourOfTheMoreConfidentOne() {
        val profiles = emptyProfiles()
        // 4 ms spans centred 1 ms (1 column) apart overlap.
        profiles.put(0, 100, 0.5f, lengthS = 0.004f)
        profiles.put(1, 101, 0.7f, lengthS = 0.004f)
        // Far enough away not to overlap.
        profiles.put(2, 150, 0.3f, lengthS = 0.004f)
        assertEquals(listOf(101, 150), extract(profiles).map { it.column })
    }

    @Test
    fun peakDroppedForOverlapDoesNotSuppressOthers() {
        val profiles = emptyProfiles()
        // B overlaps A and is dropped. C overlaps only B, so C is kept.
        profiles.put(0, 100, 0.9f, lengthS = 0.004f) // A
        profiles.put(0, 103, 0.8f, lengthS = 0.004f) // B
        profiles.put(0, 106, 0.7f, lengthS = 0.004f) // C
        // Centres are 3 ms apart with 4 ms spans: A-B and B-C overlap, A-C
        // (6 ms apart) do not.
        assertEquals(listOf(100, 106), extract(profiles).map { it.column })
    }

    @Test
    fun spansThatOnlyTouchDoNotOverlap() {
        // Exactly representable times: spans 0.375..0.625 and 0.625..0.875.
        fun peak(column: Int, timeS: Double, confidence: Float) = ChirpPeak(
            confidence = confidence, typeIndex = 0, frequencyHz = 20_000f,
            column = column, timeS = timeS, lengthS = 0.25f,
        )
        val touching = listOf(peak(1, 0.5, 0.9f), peak(2, 0.75, 0.8f))
        assertEquals(listOf(1, 2), suppressTimeOverlaps(touching).map { it.column })
        val overlapping = listOf(peak(1, 0.5, 0.9f), peak(2, 0.625, 0.8f))
        assertEquals(listOf(1), suppressTimeOverlaps(overlapping).map { it.column })
    }

    @Test
    fun overlapRemovalRunsAfterTopNAndEdgeCut() {
        // The edge peak is dropped first, so it cannot suppress its neighbour.
        val profiles = emptyProfiles()
        profiles.put(0, 24, 0.9f, lengthS = 0.01f)
        profiles.put(0, 27, 0.5f, lengthS = 0.004f)
        assertEquals(listOf(27), extract(profiles).map { it.column })
    }

    @Test
    fun edgePeakDoesNotCountTowardTopN() {
        // Edge removal runs first, so a clip-boundary peak cannot consume
        // the top-N budget.
        val profiles = emptyProfiles()
        profiles.put(0, 2, 0.99f)
        profiles.put(0, 100, 0.5f)
        profiles.put(0, 150, 0.4f)
        assertEquals(listOf(100, 150), extract(profiles, maxCount = 2).map { it.column })
    }
}
