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

import org.json.JSONObject

/** GenericBatNet `model_defaults.PEAK_NMS_KERNEL`: temporal NMS window, in columns. */
internal const val PEAK_NMS_KERNEL = 5

/** GenericBatNet `model_defaults.PEAK_MIN_CONFIDENCE`: peaks must exceed this. */
internal const val PEAK_MIN_CONFIDENCE = 0.1f

/** GenericBatNet `model_defaults.PEAK_MAX_COUNT`: peaks kept, by confidence. */
internal const val PEAK_MAX_COUNT = 10

/** GenericBatNet `model_defaults.PEAK_EDGE_MARGIN_S`: clip-edge exclusion. */
internal const val PEAK_EDGE_MARGIN_S = 0.025

/**
 * When non-null, replaces `peak_min_confidence` from every spectrogram model's
 * `model.export.json`, for tuning without editing the JSON. It must be in
 * `0.0..1.0`. It is read when the catalog builds a model's descriptor, which
 * for bundled models happens on each catalog listing, so set it before the
 * model is next opened. The descriptor's detection threshold follows it too.
 * Set it to null to use the JSON value.
 */
@Volatile
var peakMinConfidenceOverride: Float? = 0.15f

/**
 * Peak-extraction settings from a GenericBatNet `model.export.json`.
 *
 * [windowColumns] is `peak_window_columns`, [minConfidence] is
 * `peak_min_confidence`, [maxCount] is `peak_max_count`, and [edgeMarginS]
 * is `peak_edge_margin_s`.
 */
data class ChirpPeakParams(
    val windowColumns: Int,
    val minConfidence: Float,
    val maxCount: Int,
    val edgeMarginS: Double,
) {
    init {
        require(windowColumns >= 1 && windowColumns % 2 == 1) {
            "peak_window_columns must be a positive odd integer, got $windowColumns"
        }
        require(minConfidence in 0f..1f) {
            "peak_min_confidence must be in 0.0..1.0, got $minConfidence"
        }
        require(maxCount >= 1) {
            "peak_max_count must be >= 1, got $maxCount"
        }
        require(edgeMarginS >= 0.0) {
            "peak_edge_margin_s must be >= 0, got $edgeMarginS"
        }
    }

    companion object {
        /** Read the four peak fields from a parsed `model.export.json`. */
        fun fromExportJson(json: JSONObject): ChirpPeakParams = ChirpPeakParams(
            windowColumns = json.getInt("peak_window_columns"),
            minConfidence = json.getDouble("peak_min_confidence").toFloat(),
            maxCount = json.getInt("peak_max_count"),
            edgeMarginS = json.getDouble("peak_edge_margin_s"),
        )
    }
}

/** Profile frequency channels are kHz; multiply by this to recover Hz. */
internal const val PROFILE_KHZ_TO_HZ = 1000f

/**
 * One detected chirp from the exported temporal profiles.
 *
 * [column] is the time column, [timeS] its centre, and [frequencyHz] /
 * [lengthS] the profile values at that column.
 */
internal data class ChirpPeak(
    val confidence: Float,
    val typeIndex: Int,
    val frequencyHz: Float,
    val column: Int,
    val timeS: Double,
    val lengthS: Float,
) {
    val startS: Double get() = timeS - 0.5 * lengthS
    val endS: Double get() = timeS + 0.5 * lengthS
}

/** Frequency in Hz of heatmap row [row]; the first kept STFT bin is [firstFrequencyBin]. */
internal fun heatmapRowFrequencyHz(
    row: Int,
    firstFrequencyBin: Int,
    fftSize: Int,
    sampleRateHz: Int,
): Float = (firstFrequencyBin + row).toFloat() * sampleRateHz / fftSize

/** GenericBatNet `grid_times_s`: centre of time column [column], in seconds. */
internal fun heatmapColumnTimeS(column: Int, hopSamples: Int, sampleRateHz: Int): Double =
    (column + 0.5) * hopSamples / sampleRateHz

/**
 * GenericBatNet `grid_duration_s`: end of the clip that produced [nTime]
 * unpadded STFT columns.
 */
internal fun heatmapDurationS(
    nTime: Int,
    hopSamples: Int,
    fftSize: Int,
    sampleRateHz: Int,
): Double = ((nTime - 1) * hopSamples + fftSize).toDouble() / sampleRateHz

/**
 * Drop each peak whose time span overlaps a more confident peak.
 *
 * A peak spans `timeS ± lengthS / 2`. Peaks are visited from the highest
 * confidence down, and one is kept when its span is disjoint from every peak
 * already kept. Spans that only touch at an end point do not overlap, and a
 * peak dropped for overlap does not suppress others. The result is in time
 * order. Matches GenericBatNet `suppress_time_overlaps`.
 */
internal fun suppressTimeOverlaps(peaks: List<ChirpPeak>): List<ChirpPeak> {
    val kept = ArrayList<ChirpPeak>()
    for (peak in peaks.sortedByDescending { it.confidence }) {
        val overlaps = kept.any { other ->
            peak.startS < other.endS && other.startS < peak.endS
        }
        if (!overlaps) kept.add(peak)
    }
    return kept.sortedBy { it.timeS }
}

/**
 * Final detections from the exported `(3C, T)` profiles, following the
 * Python postprocess in GenericBatNet NETWORK.md ("Peak extraction").
 *
 * [profiles] is channel-major: `C` confidence rows, then `C` frequency (kHz)
 * rows, then `C` length (s) rows, each of length [nTime]. Frequency is
 * converted to Hz on the returned peaks. This then:
 *
 * 1. marks a column as a peak of type `c` when its confidence equals the
 *    maximum of the [nmsKernel]-column window around it (plateau ties
 *    all survive) and exceeds [minConfidence],
 * 2. reads frequency and length from the profiles at that column,
 * 3. drops peaks whose centre is within [edgeMarginS] of either clip end,
 * 4. keeps the [maxCount] most confident remaining peaks (ties: earlier
 *    time, then lower frequency),
 * 5. removes time overlaps with [suppressTimeOverlaps].
 *
 * The result is in time order.
 */
internal fun extractChirpPeaks(
    profiles: FloatArray,
    nTypes: Int,
    nTime: Int,
    hopSamples: Int,
    fftSize: Int,
    sampleRateHz: Int,
    minConfidence: Float = PEAK_MIN_CONFIDENCE,
    maxCount: Int = PEAK_MAX_COUNT,
    edgeMarginS: Double = PEAK_EDGE_MARGIN_S,
    nmsKernel: Int = PEAK_NMS_KERNEL,
): List<ChirpPeak> {
    require(nTypes > 0 && nTime >= 0) {
        "profiles need a positive type count and a non-negative time length, " +
            "got nTypes=$nTypes nTime=$nTime"
    }
    require(profiles.size == 3 * nTypes * nTime) {
        "profiles size ${profiles.size} != 3 * $nTypes * $nTime"
    }
    require(nmsKernel >= 1 && nmsKernel % 2 == 1) {
        "nmsKernel must be a positive odd integer, got $nmsKernel"
    }
    val half = nmsKernel / 2
    val candidates = ArrayList<ChirpPeak>()
    for (type in 0 until nTypes) {
        val confidenceBase = type * nTime
        val frequencyBase = (nTypes + type) * nTime
        val lengthBase = (2 * nTypes + type) * nTime
        for (column in 0 until nTime) {
            val confidence = profiles[confidenceBase + column]
            if (confidence <= minConfidence) continue
            var windowMax = confidence
            val from = (column - half).coerceAtLeast(0)
            val to = (column + half).coerceAtMost(nTime - 1)
            for (other in from..to) {
                val value = profiles[confidenceBase + other]
                if (value > windowMax) windowMax = value
            }
            if (confidence < windowMax) continue
            candidates.add(
                ChirpPeak(
                    confidence = confidence,
                    typeIndex = type,
                    frequencyHz = profiles[frequencyBase + column] * PROFILE_KHZ_TO_HZ,
                    column = column,
                    timeS = heatmapColumnTimeS(column, hopSamples, sampleRateHz),
                    lengthS = profiles[lengthBase + column],
                )
            )
        }
    }
    val earliestS = edgeMarginS
    val latestS = heatmapDurationS(nTime, hopSamples, fftSize, sampleRateHz) - edgeMarginS
    val interior = candidates.filter { it.timeS > earliestS && it.timeS < latestS }
    val top = interior
        .sortedWith(
            compareByDescending<ChirpPeak> { it.confidence }
                .thenBy { it.timeS }
                .thenBy { it.frequencyHz }
        )
        .take(maxCount)
    return suppressTimeOverlaps(top)
}
