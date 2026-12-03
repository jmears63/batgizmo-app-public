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

class StageTimerTest {

    @Test
    fun formatsStagesInRunOrderWithTwoDecimals() {
        val timer = StageTimer()
        timer.add("pcen", 3_214_000L)
        timer.add("blur", 450_000L)
        assertEquals("pcen 3.21 ms, blur 0.45 ms", timer.format())
    }

    @Test
    fun repeatedStageAccumulatesAndKeepsItsPlace() {
        val timer = StageTimer()
        timer.add("a", 1_000_000L)
        timer.add("b", 2_000_000L)
        timer.add("a", 500_000L)
        assertEquals("a 1.50 ms, b 2.00 ms", timer.format())
    }

    @Test
    fun timeReturnsTheBlockResultAndRecordsTheStage() {
        val timer = StageTimer()
        val result = timer.time("work") { 42 }
        assertEquals(42, result)
        assertEquals(true, timer.format().startsWith("work "))
    }

    @Test
    fun resetForgetsEarlierStages() {
        val timer = StageTimer()
        timer.add("old", 1_000_000L)
        timer.reset()
        timer.add("new", 1_000_000L)
        assertEquals("new 1.00 ms", timer.format())
    }
}
