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

import java.util.Locale

/** Milliseconds to two decimals, for timing logs. */
internal fun formatMs(ms: Double): String = String.format(Locale.US, "%.2f", ms)

/** Milliseconds for [ns] nanoseconds. */
internal fun nsToMs(ns: Long): Double = ns / 1_000_000.0

/**
 * Elapsed time per named stage of one model invocation, in the order the
 * stages first ran. A stage timed more than once accumulates. Not
 * thread-safe: each model is driven by a single inference thread.
 */
class StageTimer {
    private val stageNs = LinkedHashMap<String, Long>()

    fun reset() {
        stageNs.clear()
    }

    /** Add [ns] nanoseconds to [stage]. */
    fun add(stage: String, ns: Long) {
        stageNs[stage] = (stageNs[stage] ?: 0L) + ns
    }

    /** Run [block] and add its elapsed time to [stage]. */
    inline fun <T> time(stage: String, block: () -> T): T {
        val startedNs = System.nanoTime()
        try {
            return block()
        } finally {
            add(stage, System.nanoTime() - startedNs)
        }
    }

    /** `stage 1.23 ms, stage 4.56 ms`, in run order. */
    fun format(): String =
        stageNs.entries.joinToString(", ") { (stage, ns) -> "$stage ${formatMs(nsToMs(ns))} ms" }
}
