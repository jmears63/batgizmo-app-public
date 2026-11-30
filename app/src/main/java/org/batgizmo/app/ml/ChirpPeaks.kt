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

/** BatFilterNet `model_defaults.PEAK_MAX_COUNT`: peaks kept, by confidence. */
internal const val PEAK_MAX_COUNT = 10

/** BatFilterNet `model_defaults.PEAK_EDGE_MARGIN_S`: clip-edge exclusion. */
internal const val PEAK_EDGE_MARGIN_S = 0.025

/**
 * One detected chirp from the `centre_peaks` heatmap.
 *
 * [column] is the time column, [timeS] its centre, and [frequencyHz] the
 * row's frequency, which is the chirp type's heterodyne reference.
 * [lengthS] is the chirp length read from the `length_s` map at the peak.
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

/** BatFilterNet `grid_times_s`: centre of time column [column], in seconds. */
internal fun heatmapColumnTimeS(column: Int, hopSamples: Int, sampleRateHz: Int): Double =
    (column + 0.5) * hopSamples / sampleRateHz

/**
 * BatFilterNet `grid_duration_s`: end of the clip that produced [nTime]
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
 * order. Matches BatFilterNet `suppress_time_overlaps`.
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
 * Final detections from the network's `centre_peaks` and `length_s` maps,
 * following the Python postprocess in BatFilterNet NETWORK.md ("Peak
 * extraction").
 *
 * [peakMaps] and [lengthMapsS] are `[nTypes, nFreq, nTime]` row-major. The
 * network has already applied 5×5 non-maximum suppression and the confidence
 * threshold, so every non-zero cell of [peakMaps] is a candidate. This then:
 *
 * 1. flattens the cells into peaks, each reading its length from the same
 *    cell of [lengthMapsS],
 * 2. keeps the [maxCount] most confident (ties: earlier time, then lower
 *    frequency),
 * 3. drops peaks whose centre is within [edgeMarginS] of either clip end,
 * 4. removes time overlaps with [suppressTimeOverlaps].
 *
 * The result is in time order.
 */
internal fun extractChirpPeaks(
    peakMaps: FloatArray,
    lengthMapsS: FloatArray,
    nTypes: Int,
    nFreq: Int,
    nTime: Int,
    firstFrequencyBin: Int,
    fftSize: Int,
    hopSamples: Int,
    sampleRateHz: Int,
    maxCount: Int = PEAK_MAX_COUNT,
    edgeMarginS: Double = PEAK_EDGE_MARGIN_S,
): List<ChirpPeak> {
    require(peakMaps.size == nTypes * nFreq * nTime && lengthMapsS.size == peakMaps.size) {
        "centre_peaks size ${peakMaps.size}, length_s size ${lengthMapsS.size} " +
            "!= $nTypes * $nFreq * $nTime"
    }
    val candidates = ArrayList<ChirpPeak>()
    for (type in 0 until nTypes) {
        for (row in 0 until nFreq) {
            val base = (type * nFreq + row) * nTime
            for (column in 0 until nTime) {
                val confidence = peakMaps[base + column]
                if (confidence == 0f) continue
                candidates.add(
                    ChirpPeak(
                        confidence = confidence,
                        typeIndex = type,
                        frequencyHz = heatmapRowFrequencyHz(
                            row, firstFrequencyBin, fftSize, sampleRateHz,
                        ),
                        column = column,
                        timeS = heatmapColumnTimeS(column, hopSamples, sampleRateHz),
                        lengthS = lengthMapsS[base + column],
                    )
                )
            }
        }
    }
    val earliestS = edgeMarginS
    val latestS = heatmapDurationS(nTime, hopSamples, fftSize, sampleRateHz) - edgeMarginS
    val interior = candidates
        .sortedWith(
            compareByDescending<ChirpPeak> { it.confidence }
                .thenBy { it.timeS }
                .thenBy { it.frequencyHz }
        )
        .take(maxCount)
        .filter { it.timeS > earliestS && it.timeS < latestS }
    return suppressTimeOverlaps(interior)
}
