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

package org.batgizmo.app

import org.batgizmo.app.ml.MlDetection
import org.batgizmo.app.ml.MlResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StrongestHetrefPeakTest {

    private fun chirp(confidence: Float, timeSec: Double?, hetref: Float?) = MlDetection(
        label = "chirp",
        confidence = confidence,
        hetref = hetref,
        timeSec = timeSec,
    )

    @Test
    fun picksTheMostConfidentChirpAtItsAbsoluteTime() {
        val result = MlResult(
            detections = listOf(
                chirp(0.3f, 0.05, 40_000f),
                chirp(0.8f, 0.12, 55_000f),
                chirp(0.5f, 0.20, 70_000f),
            ),
            observedAtEpochSec = 1000.0,
        )
        assertEquals(
            AutoHeterodyneController.HetrefPeak(1000.12, 55_000f),
            strongestHetrefPeak(result),
        )
    }

    @Test
    fun equalConfidenceGoesToTheLaterChirp() {
        val result = MlResult(
            detections = listOf(
                chirp(0.6f, 0.05, 40_000f),
                chirp(0.6f, 0.20, 70_000f),
            ),
            observedAtEpochSec = 10.0,
        )
        assertEquals(
            AutoHeterodyneController.HetrefPeak(10.20, 70_000f),
            strongestHetrefPeak(result),
        )
    }

    @Test
    fun ignoresDetectionsWithoutHetrefOrTime() {
        val result = MlResult(
            detections = listOf(
                chirp(0.9f, null, 50_000f),
                chirp(0.9f, 0.1, null),
                chirp(0.2f, 0.15, 45_000f),
            ),
            observedAtEpochSec = 0.0,
        )
        assertEquals(
            AutoHeterodyneController.HetrefPeak(0.15, 45_000f),
            strongestHetrefPeak(result),
        )
    }

    @Test
    fun emptyWindowGivesNoPeak() {
        assertNull(strongestHetrefPeak(MlResult()))
    }
}
