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
 * Peak extraction from the `centre_peaks` map, against the BatFilterNet
 * grid (hop 128, FFT 512, 256 kHz, 227 rows from bin 30, 497 columns).
 */
class ChirpPeaksTest {

    private val nTypes = 4
    private val nFreq = 227
    private val nTime = 497

    private fun emptyMaps() = FloatArray(nTypes * nFreq * nTime)

    private val lengths = emptyMaps()

    private fun FloatArray.put(
        type: Int,
        row: Int,
        column: Int,
        confidence: Float,
        lengthS: Float = 0f,
    ) {
        val cell = (type * nFreq + row) * nTime + column
        this[cell] = confidence
        lengths[cell] = lengthS
    }

    private fun extract(maps: FloatArray, maxCount: Int = PEAK_MAX_COUNT) =
        extractChirpPeaks(
            maps, lengths, nTypes, nFreq, nTime,
            firstFrequencyBin = 30, fftSize = 512, hopSamples = 128,
            sampleRateHz = 256_000, maxCount = maxCount,
        )

    @Test
    fun gridMatchesTraining() {
        // Row i is bin 30 + i of a 512-point FFT at 256 kHz: 500 Hz per bin.
        assertEquals(15_000f, heatmapRowFrequencyHz(0, 30, 512, 256_000), 0f)
        assertEquals(128_000f, heatmapRowFrequencyHz(226, 30, 512, 256_000), 0f)
        // Column j is centred at (j + 0.5) hops; 128 samples is 0.5 ms.
        assertEquals(0.00025, heatmapColumnTimeS(0, 128, 256_000), 1e-12)
        assertEquals(0.10025, heatmapColumnTimeS(200, 128, 256_000), 1e-12)
        // ((497 - 1) * 128 + 512) / 256000 is the whole 64000-sample clip.
        assertEquals(0.25, heatmapDurationS(497, 128, 512, 256_000), 1e-12)
    }

    @Test
    fun peakCarriesTypeFrequencyAndTime() {
        val maps = emptyMaps()
        maps.put(type = 1, row = 2, column = 200, confidence = 0.6f, lengthS = 0.004f)
        val peaks = extract(maps)
        assertEquals(1, peaks.size)
        val peak = peaks[0]
        assertEquals(1, peak.typeIndex)
        assertEquals(16_000f, peak.frequencyHz, 0f)
        assertEquals(200, peak.column)
        assertEquals(0.10025, peak.timeS, 1e-12)
        assertEquals(0.6f, peak.confidence, 0f)
        assertEquals(0.004f, peak.lengthS, 0f)
        assertEquals(0.10025 - 0.002, peak.startS, 1e-9)
        assertEquals(0.10025 + 0.002, peak.endS, 1e-9)
    }

    @Test
    fun lengthIsReadFromTheSameTypeAndCell() {
        val maps = emptyMaps()
        // The same row and column in two types, with different lengths.
        maps.put(0, 60, 150, 0.4f, lengthS = 0.002f)
        maps.put(3, 60, 300, 0.5f, lengthS = 0.007f)
        assertEquals(listOf(0.002f, 0.007f), extract(maps).map { it.lengthS })
    }

    @Test
    fun noPeaksGivesEmptyList() {
        assertEquals(emptyList<ChirpPeak>(), extract(emptyMaps()))
    }

    @Test
    fun keepsTenMostConfidentInTimeOrder() {
        val maps = emptyMaps()
        // Twelve interior peaks, confidence rising with column; the two
        // weakest (columns 100 and 110) are cut.
        for (i in 0 until 12) {
            maps.put(0, 50, 100 + 10 * i, 0.2f + 0.05f * i)
        }
        val peaks = extract(maps)
        assertEquals(10, peaks.size)
        assertEquals((2 until 12).map { 100 + 10 * it }, peaks.map { it.column })
    }

    @Test
    fun equalConfidenceKeepsEarlierTimeThenLowerFrequency() {
        val maps = emptyMaps()
        maps.put(0, 40, 300, 0.5f)
        maps.put(0, 40, 200, 0.5f)
        assertEquals(listOf(200), extract(maps, maxCount = 1).map { it.column })

        val sameTime = emptyMaps()
        sameTime.put(0, 90, 200, 0.5f)
        sameTime.put(2, 10, 200, 0.5f)
        // Row 10 is 20 kHz; row 90 is 60 kHz.
        assertEquals(listOf(20_000f), extract(sameTime, maxCount = 1).map { it.frequencyHz })
    }

    @Test
    fun dropsPeaksWithin25MsOfEitherEnd() {
        val maps = emptyMaps()
        // 25 ms is 50 columns at 0.5 ms. Column 49 is at 24.75 ms, column 50 at 25.25 ms.
        maps.put(0, 50, 49, 0.9f)
        maps.put(0, 50, 50, 0.8f)
        // The clip ends at 250 ms; the cut is 225 ms. Column 449 is at
        // 224.75 ms, column 450 at 225.25 ms.
        maps.put(0, 50, 449, 0.7f)
        maps.put(0, 50, 450, 0.6f)
        assertEquals(listOf(50, 449), extract(maps).map { it.column })
    }

    @Test
    fun overlappingPeakIsDroppedInFavourOfTheMoreConfidentOne() {
        val maps = emptyMaps()
        // 4 ms spans centred 1 ms (2 columns) apart overlap.
        maps.put(0, 50, 200, 0.5f, lengthS = 0.004f)
        maps.put(1, 80, 202, 0.7f, lengthS = 0.004f)
        // Far enough away not to overlap.
        maps.put(2, 50, 300, 0.3f, lengthS = 0.004f)
        assertEquals(listOf(202, 300), extract(maps).map { it.column })
    }

    @Test
    fun peakDroppedForOverlapDoesNotSuppressOthers() {
        val maps = emptyMaps()
        // B overlaps A and is dropped. C overlaps only B, so C is kept.
        maps.put(0, 50, 200, 0.9f, lengthS = 0.004f) // A
        maps.put(0, 50, 206, 0.8f, lengthS = 0.004f) // B
        maps.put(0, 50, 212, 0.7f, lengthS = 0.004f) // C
        // Centres are 3 ms apart with 4 ms spans: A-B and B-C overlap, A-C
        // (6 ms apart) do not.
        assertEquals(listOf(200, 212), extract(maps).map { it.column })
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
        val maps = emptyMaps()
        maps.put(0, 50, 48, 0.9f, lengthS = 0.01f)
        maps.put(0, 50, 52, 0.5f, lengthS = 0.004f)
        assertEquals(listOf(52), extract(maps).map { it.column })
    }

    @Test
    fun edgePeakStillCountsTowardTopN() {
        // Python takes the top N first, then drops edge peaks, so an edge
        // peak uses up a place.
        val maps = emptyMaps()
        maps.put(0, 50, 5, 0.99f)
        maps.put(0, 50, 200, 0.5f)
        maps.put(0, 50, 300, 0.4f)
        assertEquals(listOf(200), extract(maps, maxCount = 2).map { it.column })
    }
}
