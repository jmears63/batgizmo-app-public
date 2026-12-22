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

import android.content.res.AssetManager
import org.tensorflow.lite.DataType
import timber.log.Timber
import java.util.Locale

/**
 * TFLite model whose input is a packed STFT spectrogram.
 *
 * The graph input is `[1, 1, freq, time]`: one channel, frequency increasing
 * along the third axis, time along the fourth. [MlModelInput.Spectrogram]
 * is packed time-major (each frame holds every frequency bin). This class
 * transposes that packing into the graph layout.
 *
 * [infer] returns the output tensors the model consumes (see
 * [SpectrogramOutputIndices.consumedIndices]). [predict] returns the
 * presence-probability map only, already in `[0, 1]`, one value per
 * label. [chirps] turns that series into chirps via [spectrogramChirps].
 *
 * Abstract base for spectrogram TFLite models such as [GenericBatNetModel].
 * Not thread-safe.
 */
abstract class SpectrogramModel(
    assets: AssetManager,
    override val descriptor: MlModelDescriptor,
    numThreads: Int = DEFAULT_TFLITE_NUM_THREADS,
) : MlModelBase {

    private val session: CompiledModelSession
    private val nFreqBins: Int
    private val nFrames: Int
    private val presenceIndex: Int?
    private val fmaxeIndex: Int?
    private val pulseLengthIndex: Int?
    private val typeProbIndex: Int?
    private val hetrefLowIndex: Int?
    private val hetrefHighIndex: Int?
    private val hetrefMidIndex: Int?
    private val profilesIndex: Int?
    /** Outputs copied back from the graph; the others are never read. */
    private val consumedOutputIndices: Set<Int>

    /**
     * Elapsed time per stage of the current [predict], logged once when it
     * finishes. Subclasses time their own [preprocessSpectrogram] stages here.
     */
    protected val stageTimer = StageTimer()
    private val firstFrequencyBin: Int
    private val fftSize: Int
    private val hopSamples: Int
    private val clipDurationSec: Double
    private var presence: FloatArray = FloatArray(0)
    private var fmaxeHz: FloatArray = FloatArray(0)
    private var pulseLengthS: FloatArray = FloatArray(0)
    /** Channel-major `[nTypes * nBins]`, or empty when the graph has no type head. */
    private var typeProb: FloatArray = FloatArray(0)
    private var nTypes: Int = 0
    private var hetrefLowHz: FloatArray = FloatArray(0)
    private var hetrefHighHz: FloatArray = FloatArray(0)
    private var hetrefMidHz: FloatArray = FloatArray(0)
    /** Per-bin heterodyne reference used for labels and chirps. */
    private var hetrefHz: FloatArray = FloatArray(0)
    /** Chirps from the last [predict] of a profiles graph; null for other graphs. */
    private var heatmapChirps: List<SpectrogramChirp>? = null

    init {
        val stft = requireNotNull(descriptor.stft) {
            "spectrogram_tflite requires stft (model ${descriptor.id})"
        }
        val paths = descriptor.resourcePaths
        firstFrequencyBin = stft.firstFrequencyBin
        fftSize = stft.fftSize
        hopSamples = stft.hopSamples
        nFreqBins = stft.keptFreqBins()
        nFrames = stft.nFrames(descriptor.windowSamples)
        session = openCompiledSession(
            assets,
            paths.root,
            paths.classifierOrModel,
            numThreads,
            concreteInputShape = intArrayOf(1, 1, nFreqBins, nFrames),
        )
        require(session.inputDataType == DataType.FLOAT32) {
            "spectrogram input must be float32 (model ${descriptor.id})"
        }
        val shape = session.inputShapes[0]
        require(shape.size == 4) {
            "spectrogram input rank ${shape.size} != 4 " +
                "(shape=${shape.contentToString()}, model ${descriptor.id})"
        }
        require(dimMatches(shape[0], 1) && dimMatches(shape[1], 1)) {
            "spectrogram input must be [1, 1, freq, time], got ${shape.contentToString()}"
        }
        require(dimMatches(shape[2], nFreqBins) && dimMatches(shape[3], nFrames)) {
            "spectrogram input ${shape.contentToString()} != " +
                "[1, 1, $nFreqBins, $nFrames] " +
                "(fft=${stft.fftSize}, hop=${stft.hopSamples}, " +
                "firstFrequencyBin=${stft.firstFrequencyBin}, " +
                "windowSamples=${descriptor.windowSamples})"
        }
        session.outputDataTypes.forEachIndexed { index, dataType ->
            require(dataType == DataType.FLOAT32) {
                "spectrogram output $index must be float32 (model ${descriptor.id})"
            }
        }
        val outputNames = session.outputNames
        val outputShapes = session.outputShapes
        val labelCount = descriptor.labelCatalog.size
        val resolved = resolveSpectrogramOutputs(outputNames, outputShapes, labelCount)
        presenceIndex = resolved.presenceIndex
        fmaxeIndex = resolved.fmaxeIndex
        pulseLengthIndex = resolved.pulseLengthIndex
        typeProbIndex = resolved.typeProbIndex
        hetrefLowIndex = resolved.hetrefLowIndex
        hetrefHighIndex = resolved.hetrefHighIndex
        hetrefMidIndex = resolved.hetrefMidIndex
        profilesIndex = resolved.profilesIndex
        consumedOutputIndices = resolved.consumedIndices
        Timber.i(
            "SpectrogramModel[${descriptor.id}]: reading outputs $consumedOutputIndices of " +
                "names=$outputNames, shapes=${outputShapes.map { it.contentToString() }}"
        )
        clipDurationSec = descriptor.windowSamples.toDouble() / descriptor.sampleRateHz.toDouble()
    }

    /**
     * Optional transform of the packed STFT spectrogram before the
     * graph input is built. [values] is frame-major
     * (`frame * nFreqBins + bin`). The base implementation returns
     * [values] unchanged.
     */
    protected open fun preprocessSpectrogram(
        values: FloatArray,
        nFrames: Int,
        nFreqBins: Int,
    ): FloatArray = values

    /**
     * Run the graph on one spectrogram. Each entry is one output tensor,
     * in graph order, with [SpectrogramOutput.values] in row-major order.
     * Only outputs the model consumes are copied back; the values of every
     * other entry are empty.
     */
    fun infer(input: MlModelInput): List<SpectrogramOutput> {
        val spectrogram = when (input) {
            is MlModelInput.Spectrogram -> input
            is MlModelInput.PcmWindow ->
                error("spectrogram_tflite expects a spectrogram (model ${descriptor.id})")
        }
        require(spectrogram.nFrames == nFrames && spectrogram.nFreqBins == nFreqBins) {
            "spectrogram is ${spectrogram.nFreqBins}×${spectrogram.nFrames}, " +
                "model expects $nFreqBins×$nFrames"
        }
        val prepared = preprocessSpectrogram(
            spectrogram.values, nFrames, nFreqBins,
        )
        require(prepared.size == nFrames * nFreqBins) {
            "preprocessed spectrogram size ${prepared.size} != $nFrames * $nFreqBins " +
                "(model ${descriptor.id})"
        }
        val flat = stageTimer.time("pack-nchw") {
            flattenFloats(spectrogramToNchw(prepared, nFrames, nFreqBins))
        }
        val outputs = session.run(flat, consumedOutputIndices)
        val run = session.lastRunTimings
        stageTimer.add("write-input-buffer", run.inputCopyNs)
        // GPU CompiledModel.run() only queues work; CPU run() waits until done.
        val invokeStage =
            if (session.onGpu) "enqueue-tflite[${session.deviceName}]"
            else "run-tflite[${session.deviceName}]"
        stageTimer.add(invokeStage, run.runNs)
        stageTimer.add("wait-and-read-output", run.outputCopyNs)
        return List(outputs.size) { index ->
            SpectrogramOutput(session.outputShapes[index].copyOf(), outputs[index])
        }
    }

    /**
     * Runs [predictTimed], then logs the elapsed time of every stage of this
     * invocation after the shared STFT and before the chirps are chosen.
     */
    override fun predict(input: MlModelInput): FloatArray {
        stageTimer.reset()
        val startedNs = System.nanoTime()
        val result = predictTimed(input)
        val totalNs = System.nanoTime() - startedNs
        val chirpsText = heatmapChirps?.let { ", chirps ${it.size}" }.orEmpty()
        Timber.i(
            "SpectrogramModel[${descriptor.id}]: ${stageTimer.format()}, " +
                "total ${formatMs(nsToMs(totalNs))} ms " +
                "(input $nFreqBins×$nFrames$chirpsText)"
        )
        return result
    }

    private fun predictTimed(input: MlModelInput): FloatArray {
        val outputs = infer(input)
        val labelCount = descriptor.labelCatalog.size
        val profileIndex = profilesIndex
        if (profileIndex != null) {
            return predictProfiles(outputs[profileIndex], labelCount)
        }
        // A graph that omits these heads leaves the series at zero.
        presence = perBinOrZeros(outputs, presenceIndex, labelCount, "presence")
        fmaxeHz = perBinOrZeros(outputs, fmaxeIndex, labelCount, "fmaxe")
        pulseLengthS = perBinOrZeros(outputs, pulseLengthIndex, labelCount, "pulse length")

        val typeIndex = typeProbIndex
        if (typeIndex != null) {
            val typeOut = outputs[typeIndex]
            val shape = typeOut.shape
            nTypes = typeChannelCount(shape, presence.size)
            require(typeOut.values.size == nTypes * presence.size) {
                "type_prob length ${typeOut.values.size} != " +
                    "$nTypes * ${presence.size} (model ${descriptor.id})"
            }
            typeProb = typeOut.values
        } else {
            nTypes = 0
            typeProb = FloatArray(0)
        }

        hetrefLowHz = optionalPerBin(outputs, hetrefLowIndex, presence.size, "hetref_low")
        hetrefHighHz = optionalPerBin(outputs, hetrefHighIndex, presence.size, "hetref_high")
        hetrefMidHz = optionalPerBin(outputs, hetrefMidIndex, presence.size, "hetref_mid")
        hetrefHz = FloatArray(presence.size) { bin ->
            hetrefAtBin(
                bin = bin,
                nBins = presence.size,
                nTypes = nTypes,
                typeProb = typeProb,
                hetrefLowHz = hetrefLowHz,
                hetrefHighHz = hetrefHighHz,
                hetrefMidHz = hetrefMidHz,
                fmaxeHz = fmaxeHz,
            )
        }
        return presence
    }

    /**
     * Profiles graph: extract the chirps from the `(1, 3C, T)` tensor, then
     * fill the per-column series that labels and the label catalog are
     * indexed by. A column with several chirps holds the most confident one.
     * Returns the presence series.
     */
    private fun predictProfiles(
        profiles: SpectrogramOutput,
        labelCount: Int,
    ): FloatArray {
        val shape = profiles.shape
        val nTypes = profileTypeCount(shape, nFrames)
        require(nTypes > 0) {
            "profiles shape ${shape.contentToString()} != [1, 3C, $nFrames] " +
                "(model ${descriptor.id})"
        }
        require(nFrames == labelCount) {
            "$nFrames time columns != $labelCount labels (model ${descriptor.id})"
        }
        val peakParams = requireNotNull(descriptor.peakParams) {
            "profiles graph requires peak settings from model.export.json " +
                "(model ${descriptor.id})"
        }
        val found = stageTimer.time("extract-peaks") {
            extractChirpPeaks(
                profiles = profiles.values,
                nTypes = nTypes,
                nTime = nFrames,
                hopSamples = hopSamples,
                fftSize = fftSize,
                sampleRateHz = sampleRateHz,
                minConfidence = peakParams.minConfidence,
                maxCount = peakParams.maxCount,
                edgeMarginS = peakParams.edgeMarginS,
                nmsKernel = peakParams.windowColumns,
            )
        }
        presence = FloatArray(labelCount)
        hetrefHz = FloatArray(labelCount)
        for (peak in found) {
            if (peak.confidence <= presence[peak.column]) continue
            presence[peak.column] = peak.confidence
            hetrefHz[peak.column] = peak.frequencyHz
        }
        heatmapChirps = found.map {
            SpectrogramChirp(it.column, it.timeS, it.confidence, it.frequencyHz)
        }
        return presence
    }

    /**
     * Chirps from the last [predict], in time order. A profiles graph
     * yields its extracted peaks at or above [threshold]; any other graph
     * goes through [spectrogramChirps].
     */
    internal fun chirps(threshold: Float): List<SpectrogramChirp> =
        heatmapChirps?.filter { it.presence >= threshold }
            ?: spectrogramChirps(
            presence = presence,
            hetrefHz = hetrefHz,
            pulseLengthS = pulseLengthS,
            durationSec = clipDurationSec,
            threshold = threshold,
        )

    /**
     * Turn presence / hetref / pulse-length series into chirps. Subclasses
     * supply the peak and overlap rules for their model family.
     */
    internal abstract fun spectrogramChirps(
        presence: FloatArray,
        hetrefHz: FloatArray,
        pulseLengthS: FloatArray,
        durationSec: Double,
        threshold: Float,
    ): List<SpectrogramChirp>

    override fun detectionLabel(index: Int, catalogLabel: String): String {
        heatmapChirps?.let { chirps ->
            val chirp = chirps.filter { it.binIndex == index }.maxByOrNull { it.presence }
                ?: return catalogLabel
            return formatChirpLabel(chirp.timeSec, chirp.hetrefHz)
        }
        val hz = hetrefHz.getOrNull(index) ?: return catalogLabel
        val nBins = hetrefHz.size
        if (nBins == 0) return catalogLabel
        return formatChirpLabel(binCentreSec(index, nBins, clipDurationSec), hz)
    }

    override fun close() {
        session.close()
    }

    companion object {
        private fun dimMatches(actual: Int, expected: Int): Boolean =
            actual == expected || actual == -1

        /** Per-bin output at [index], or empty when the graph has no such head. */
        private fun optionalPerBin(
            outputs: List<SpectrogramOutput>,
            index: Int?,
            nBins: Int,
            name: String,
        ): FloatArray {
            if (index == null) return FloatArray(0)
            val values = outputs[index].values
            require(values.size == nBins) {
                "$name output length ${values.size} != $nBins"
            }
            return values
        }

        /** Like [optionalPerBin], but [nBins] zeros when the graph has no such head. */
        private fun perBinOrZeros(
            outputs: List<SpectrogramOutput>,
            index: Int?,
            nBins: Int,
            name: String,
        ): FloatArray =
            if (index == null) FloatArray(nBins) else optionalPerBin(outputs, index, nBins, name)
    }
}

/**
 * Resolved LiteRT output indices for a GenericBatNet-style heatmap graph.
 *
 * Export order (after sorting like GenericBatNet `_tflite_output_key`) is
 * presence, FmaxE, pulse length, type, then optional hetref_low/high/mid
 * (or a legacy fmin/fmax pair). Semantic name fragments override when
 * present.
 */
internal data class SpectrogramOutputIndices(
    val presenceIndex: Int?,
    val fmaxeIndex: Int?,
    val pulseLengthIndex: Int?,
    val typeProbIndex: Int?,
    val hetrefLowIndex: Int?,
    val hetrefHighIndex: Int?,
    val hetrefMidIndex: Int?,
    /** `profiles` `[1, 3C, time]` temporal profiles of a GenericBatNet graph. */
    val profilesIndex: Int? = null,
) {
    /** Every output the model reads back; all others are left uncopied. */
    val consumedIndices: Set<Int> = listOfNotNull(
        presenceIndex, fmaxeIndex, pulseLengthIndex, typeProbIndex,
        hetrefLowIndex, hetrefHighIndex, hetrefMidIndex, profilesIndex,
    ).toSet()
}

/**
 * First digit-only `_`-separated part of [name], else [fallbackIndex].
 * Matches GenericBatNet `_tflite_output_key`.
 */
internal fun tfliteOutputKey(name: String, fallbackIndex: Int): Int {
    for (part in name.split('_')) {
        if (part.isNotEmpty() && part.all { it.isDigit() }) return part.toInt()
    }
    return fallbackIndex
}

/** Output indices sorted into GenericBatNet export order. */
internal fun sortedExportOutputOrder(names: List<String>): List<Int> =
    names.indices.sortedBy { index -> tfliteOutputKey(names[index], index) }

internal fun resolveSpectrogramOutputs(
    names: List<String>,
    shapes: List<IntArray>,
    labelCount: Int,
): SpectrogramOutputIndices {
    require(names.size == shapes.size && names.isNotEmpty()) {
        "spectrogram model output names/shapes mismatch"
    }
    fun named(fragment: String): Int? =
        names.indexOfFirst { it.contains(fragment, ignoreCase = true) }
            .takeIf { it >= 0 }

    val order = sortedExportOutputOrder(names)

    // Graphs whose output is the `[1, 3C, time]` profiles tensor (confidence,
    // frequency kHz, length s). [SpectrogramModel.predict] extracts the chirps
    // from it. The per-bin heads stay unresolved.
    val profiles = named("profiles")
        ?: names.indices.firstOrNull { profileTypeCount(shapes[it], labelCount) > 0 }
    if (profiles != null) {
        require(profileTypeCount(shapes[profiles], labelCount) > 0) {
            "profiles shape ${shapes[profiles].contentToString()} is not [1, 3C, $labelCount]"
        }
        return SpectrogramOutputIndices(
            presenceIndex = null,
            fmaxeIndex = null,
            pulseLengthIndex = null,
            typeProbIndex = null,
            hetrefLowIndex = null,
            hetrefHighIndex = null,
            hetrefMidIndex = null,
            profilesIndex = profiles,
        )
    }
    // A single output is the type-occupancy heatmap alone: none of the
    // per-bin heads are exported, so they stay unresolved.
    require(order.size in setOf(1, 3, 4, 6, 7)) {
        "spectrogram model has ${order.size} outputs; expected 1, 3–4, 6, or 7"
    }
    val hasPerBinHeads = order.size >= 3

    val presence = named("presence") ?: order[0].takeIf { hasPerBinHeads }
    val fmaxe = named("fmaxe") ?: order.getOrNull(1)?.takeIf { hasPerBinHeads }
    val pulse = named("pulse") ?: order.getOrNull(2)?.takeIf { hasPerBinHeads }
    for ((label, index) in listOf(
        "presence" to presence,
        "fmaxe" to fmaxe,
        "pulse" to pulse,
    )) {
        if (index == null) continue
        require(isPerBinOutput(shapes[index], labelCount)) {
            "$label shape ${shapes[index].contentToString()} is not $labelCount"
        }
    }

    // Only a per-bin `[…, nTypes, labelCount]` tensor is a usable type head.
    // The `[1, nTypes, freq, time]` heatmap form is not consumed yet.
    val type = named("type_prob")?.takeIf { typeChannelCount(shapes[it], labelCount) > 0 }
        ?: order.getOrNull(3)?.takeIf { typeChannelCount(shapes[it], labelCount) > 0 }
        ?: shapes.indices.firstOrNull { typeChannelCount(shapes[it], labelCount) > 0 }

    val hetrefLow = named("hetref_low")
        ?: order.getOrNull(4)?.takeIf { order.size == 7 }
    val hetrefHigh = named("hetref_high")
        ?: order.getOrNull(5)?.takeIf { order.size == 7 }
    val hetrefMid = named("hetref_mid")
        ?: order.getOrNull(6)?.takeIf { order.size == 7 }
    for ((label, index) in listOf(
        "hetref_low" to hetrefLow,
        "hetref_high" to hetrefHigh,
        "hetref_mid" to hetrefMid,
    )) {
        if (index == null) continue
        require(isPerBinOutput(shapes[index], labelCount)) {
            "$label shape ${shapes[index].contentToString()} is not $labelCount"
        }
    }

    return SpectrogramOutputIndices(
        presenceIndex = presence,
        fmaxeIndex = fmaxe,
        pulseLengthIndex = pulse,
        typeProbIndex = type,
        hetrefLowIndex = hetrefLow,
        hetrefHighIndex = hetrefHigh,
        hetrefMidIndex = hetrefMid,
    )
}

/**
 * Chirp-type count of a profiles tensor whose last axis is [nTime], else 0.
 * Accepts `[3C, nTime]` or `[1, 3C, nTime]`. `C` is `channels / 3`.
 */
internal fun profileTypeCount(shape: IntArray, nTime: Int): Int {
    if (shape.isEmpty() || shape.last() != nTime) return 0
    val channels = when (shape.size) {
        2 -> shape[0]
        3 -> if (shape[0] == 1 || shape[0] == -1) shape[1] else 0
        else -> 0
    }
    if (channels <= 0 || channels % 3 != 0) return 0
    return channels / 3
}

/**
 * Number of type channels when [shape] ends with [labelCount] time bins,
 * else 0. Accepts `[nTypes, nBins]` or `[1, nTypes, nBins]`.
 */
internal fun typeChannelCount(shape: IntArray, labelCount: Int): Int {
    if (shape.isEmpty() || shape.last() != labelCount) return 0
    return when (shape.size) {
        2 -> shape[0].takeIf { it > 0 } ?: 0
        3 -> if (shape[0] == 1 || shape[0] == -1) shape[1].takeIf { it > 0 } ?: 0 else 0
        else -> 0
    }
}

private fun isPerBinOutput(shape: IntArray, labelCount: Int): Boolean {
    if (shape.size > 2) return false
    val flat = shape.fold(1) { acc, dim -> if (dim > 0) acc * dim else acc }
    return flat == labelCount
}

/** Heterodyne reference in Hz, shown in kHz to 0.1 kHz. */
internal fun formatHetrefKhz(hz: Float): String =
    "%.1f kHz".format(Locale.US, hz / 1000f)

/** Chirp time in seconds and hetref in kHz. */
internal fun formatChirpLabel(timeSec: Double, hetrefHz: Float): String =
    "%.3f s  %s".format(Locale.US, timeSec, formatHetrefKhz(hetrefHz))

/** Centre of bin [binIndex] in a clip of [nBins] bins and [durationSec] seconds. */
internal fun binCentreSec(binIndex: Int, nBins: Int, durationSec: Double): Double =
    (binIndex + 0.5) / nBins * durationSec

/**
 * GenericBatNet chirp-type channel order, matching the LiteRT `type_prob`
 * axis and GenericBatNet `CHIRP_TYPES`.
 */
internal val GENERIC_BAT_NET_CHIRP_TYPES = listOf(
    "hockeystick",
    "qcf",
    "staple",
    "sigmoid",
)

internal enum class HetrefField { Low, High, Mid }

/**
 * Which hetref head a chirp type trains: hockeystick/qCF → low (fmin),
 * staple → high (fmax), otherwise mid ((fmin+fmax)/2).
 */
internal fun hetrefFieldForType(chirpType: String): HetrefField = when (chirpType) {
    "hockeystick", "qcf" -> HetrefField.Low
    "staple" -> HetrefField.High
    else -> HetrefField.Mid
}

/**
 * Argmax type channel at [bin], then the matching hetref series value.
 * Falls back to [fmaxeHz] when type or hetref heads are absent.
 */
internal fun hetrefAtBin(
    bin: Int,
    nBins: Int,
    nTypes: Int,
    typeProb: FloatArray,
    hetrefLowHz: FloatArray,
    hetrefHighHz: FloatArray,
    hetrefMidHz: FloatArray,
    fmaxeHz: FloatArray,
): Float {
    if (nTypes <= 0 || typeProb.size != nTypes * nBins) {
        return fmaxeHz[bin]
    }
    var bestType = 0
    var bestScore = typeProb[bin]
    for (type in 1 until nTypes) {
        val score = typeProb[type * nBins + bin]
        if (score > bestScore) {
            bestScore = score
            bestType = type
        }
    }
    val typeName = GENERIC_BAT_NET_CHIRP_TYPES.getOrElse(bestType) { "sigmoid" }
    val series = when (hetrefFieldForType(typeName)) {
        HetrefField.Low -> hetrefLowHz
        HetrefField.High -> hetrefHighHz
        HetrefField.Mid -> hetrefMidHz
    }
    return if (series.size == nBins) series[bin] else fmaxeHz[bin]
}

/**
 * One chirp kept from a presence series.
 *
 * [timeSec] is the centre of [binIndex]. [hetrefHz] is the heterodyne
 * reference for that bin (type-selected when heads are present).
 */
internal data class SpectrogramChirp(
    val binIndex: Int,
    val timeSec: Double,
    val presence: Float,
    val hetrefHz: Float,
)

/** One float output tensor from [SpectrogramModel.infer]. */
class SpectrogramOutput(
    val shape: IntArray,
    val values: FloatArray,
)

/**
 * Transpose a time-major packed spectrogram into `[1, 1, freq, time]`.
 * Packed index is `frame * nFreqBins + bin`.
 */
internal fun spectrogramToNchw(
    values: FloatArray,
    nFrames: Int,
    nFreqBins: Int,
): Array<Array<Array<FloatArray>>> {
    require(values.size == nFrames * nFreqBins) {
        "spectrogram size ${values.size} != $nFrames * $nFreqBins"
    }
    val nchw = Array(1) { Array(1) { Array(nFreqBins) { FloatArray(nFrames) } } }
    val plane = nchw[0][0]
    for (frame in 0 until nFrames) {
        val base = frame * nFreqBins
        for (bin in 0 until nFreqBins) {
            plane[bin][frame] = values[base + bin]
        }
    }
    return nchw
}

/** Nested float arrays whose component type matches [shape] (rank 1..4). */
internal fun allocateFloatOutput(shape: IntArray): Any {
    require(shape.isNotEmpty() && shape.all { it > 0 }) {
        "output shape ${shape.contentToString()} is not a fixed float tensor"
    }
    return when (shape.size) {
        1 -> FloatArray(shape[0])
        2 -> Array(shape[0]) { FloatArray(shape[1]) }
        3 -> Array(shape[0]) { Array(shape[1]) { FloatArray(shape[2]) } }
        4 -> Array(shape[0]) {
            Array(shape[1]) { Array(shape[2]) { FloatArray(shape[3]) } }
        }
        else -> error("output rank ${shape.size} is not supported")
    }
}

internal fun flattenFloats(node: Any): FloatArray {
    val out = FloatArray(countFloats(node))
    writeFloats(node, out, 0)
    return out
}

private fun countFloats(node: Any): Int = when (node) {
    is FloatArray -> node.size
    is Array<*> -> node.sumOf { countFloats(it!!) }
    else -> error("unexpected tensor node ${node.javaClass}")
}

private fun writeFloats(node: Any, dest: FloatArray, offset: Int): Int = when (node) {
    is FloatArray -> {
        node.copyInto(dest, offset)
        offset + node.size
    }
    is Array<*> -> {
        var cursor = offset
        for (child in node) {
            cursor = writeFloats(child!!, dest, cursor)
        }
        cursor
    }
    else -> error("unexpected tensor node ${node.javaClass}")
}
