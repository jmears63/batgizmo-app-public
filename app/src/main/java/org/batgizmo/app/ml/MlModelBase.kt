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

/**
 * How a model turns audio windows into class scores.
 */
enum class MlModelKind {
    /** BirdNET embeddings TFLite, then a regional linear head. */
    EMBED_THEN_CLASSIFY,

    /** Single end-to-end TFLite (e.g. stock BirdNET, simple BYO). */
    SINGLE_TFLITE,

    /**
     * Single TFLite whose input is a spectrogram `[1, 1, freq, time]`.
     * Requires [MlModelDescriptor.stft].
     */
    SPECTROGRAM_TFLITE,
}

/**
 * Metadata for an Auto Id model variant (loaded without opening TFLite).
 *
 * [id] is stable for settings / suppressions (e.g. `battybirdnet/uk-256khz`).
 */
data class MlModelDescriptor(
    val id: String,
    val displayName: String,
    val familyId: String,
    val familyDisplayName: String,
    val kind: MlModelKind,
    val sampleRateHz: Int,
    val windowSamples: Int,
    val overlapFraction: Float,
    val minSampleRateHz: Int,
    val detectionThreshold: Float,
    val languages: List<String>,
    val labelCatalog: List<LabelCatalogEntry>,
    /** Absolute asset or file paths resolved for this variant. */
    val resourcePaths: MlResourcePaths,
    /** When false, Settings hides/disables the Auto Id Suppressions control. */
    val enableSuppressionsButton: Boolean = true,
    /**
     * Optional preferred variant id for this family (from family.json
     * `defaultVariantId`). When set and present, Settings lists it first.
     */
    val familyDefaultVariantId: String? = null,
    /** True for bring-your-own packs under the app-private models directory. */
    val isByom: Boolean = false,
    /**
     * Optional pack version string (BYOM `byom.json` `version`). Null for
     * bundled models that do not declare one.
     */
    val versionName: String? = null,
    /**
     * Optional log-power STFT before inference. Null / omitted in JSON ⇒
     * raw PCM windows ([MlModelInput.PcmWindow]).
     */
    val stft: MlStftParams? = null,
    /**
     * Optional per-row feature column names (BYOM `model.outputColumns`).
     * Null ⇒ classic flat `[batch, outputSize]` class logits.
     * Non-null ⇒ each of the [outputSize] label rows is a vector of these
     * columns; confidence currently comes from [BYOM_CONFIDENCE_COLUMN].
     */
    val outputColumns: List<String>? = null,
    /**
     * True for an internal family (`family.json` `liveSystem`). Omitted in JSON
     * means false. Bring-your-own packs are never live-system families.
     */
    val liveSystem: Boolean = false,
    /**
     * When true, the STFT stage emits unnormalized |X| and preprocess
     * applies PCEN. From family.json `preprocess.pcen`; omitted means
     * false.
     */
    val pcen: Boolean = false,
    /**
     * When true, each frequency band loses its mean over time and is
     * clipped at zero (BatDetect2 `denoise_spec_avg`). From family.json
     * `preprocess.subtractNoiseBaseline`; omitted means false.
     */
    val subtractNoiseBaseline: Boolean = false,
    /**
     * Sigma, in spectrogram bins, of the Gaussian blur applied along time
     * after the other preprocessing. From family.json
     * `preprocess.gaussianSigmaTimeBins`; omitted or 0 means no blur.
     */
    val gaussianSigmaTimeBins: Float = 0f,
    /**
     * Peak-extraction settings from the variant's `model.export.json`.
     * Required for a GenericBatNet profiles graph; null for other kinds.
     */
    val peakParams: ChirpPeakParams? = null,
    /**
     * Number of infer threads for this model, each with its own compiled
     * model instance. From family.json `inferInstances`; omitted means
     * [DEFAULT_INFER_INSTANCES]. Always at least 1.
     */
    val inferInstances: Int = DEFAULT_INFER_INSTANCES,
    /**
     * When false, the model is compiled for the CPU only. From family.json
     * `allowGPU`; omitted means true (GPU requested, with CPU fallback).
     */
    val allowGpu: Boolean = true,
) {
    init {
        require(inferInstances >= 1) {
            "inferInstances must be >= 1 (got $inferInstances, model $id)"
        }
    }

    /** Stable label keys; computed once (BirdNET has ~6.5k classes). */
    val labelKeys: List<String> = labelCatalog.map { it.key }

    /** Per-class discard flags; computed once. */
    val labelDiscard: List<Boolean> = labelCatalog.map { it.discard }
}

/**
 * Resolved model file locations (assets paths or absolute filesystem paths).
 */
data class MlResourcePaths(
    val root: ModelResourceRoot,
    val embeddingsRelativeOrNull: String?,
    val classifierOrModel: String,
    /** Labels JSON path relative to [root]; null when the model needs no labels file. */
    val labels: String?,
    /**
     * Optional species-range (geo) TFLite path relative to [root], e.g.
     * `../../BirdNET_…_MData_Model_FP16.tflite` for BirdNET.
     */
    val geoModelRelativeOrNull: String? = null,
    /** Occurrence threshold for [geoModelRelativeOrNull]; unused if geo model absent. */
    val geoThreshold: Float = 0.03f,
)

/** Where model bytes live. */
sealed class ModelResourceRoot {
    data class Assets(val baseAssetDir: String) : ModelResourceRoot()
    data class Files(val baseDir: java.io.File) : ModelResourceRoot()
}

/**
 * Runtime Auto Id model. Not thread-safe; use from a single infer worker.
 */
interface MlModelBase : AutoCloseable {
    val descriptor: MlModelDescriptor

    val id: String get() = descriptor.id
    val displayName: String get() = descriptor.displayName
    val sampleRateHz: Int get() = descriptor.sampleRateHz
    val windowSamples: Int get() = descriptor.windowSamples
    val overlapFraction: Float get() = descriptor.overlapFraction
    val minSampleRateHz: Int get() = descriptor.minSampleRateHz
    val detectionThreshold: Float get() = descriptor.detectionThreshold
    val languages: List<String> get() = descriptor.languages
    val labelCatalog: List<LabelCatalogEntry> get() = descriptor.labelCatalog

    val labelKeys: List<String> get() = descriptor.labelKeys
    val labelDiscard: List<Boolean> get() = descriptor.labelDiscard

    fun labelsFor(languageIndex: Int): List<String> {
        val col = coerceLanguageIndex(languageIndex)
        return labelCatalog.map { it.displayName(col) }
    }

    fun coerceLanguageIndex(languageIndex: Int): Int {
        if (languages.isEmpty()) return 0
        return if (languageIndex in languages.indices) languageIndex else 0
    }

    /**
     * Text shown for score [index]. [catalogLabel] is the label-catalog name.
     */
    fun detectionLabel(index: Int, catalogLabel: String): String = catalogLabel

    /**
     * Classify one analysis frame. Input kind must match [descriptor.stft]
     * ([MlModelInput.PcmWindow] when null, [MlModelInput.Spectrogram] otherwise).
     * Returns scores in `[0, 1]` aligned with [labelCatalog].
     */
    fun predict(input: MlModelInput): FloatArray
}

/** Default LiteRT thread count for interpreters. */
const val DEFAULT_TFLITE_NUM_THREADS = 2    // I think this only makes a difference for CPU inference, not GPU.

/** Default number of infer threads (and compiled model instances) per model. */
const val DEFAULT_INFER_INSTANCES = 1

/**
 * Confidence column when [MlModelDescriptor.outputColumns] is set.
 * Temporary until BYOM can name the score column explicitly.
 */
const val BYOM_CONFIDENCE_COLUMN = "hs_prob"
