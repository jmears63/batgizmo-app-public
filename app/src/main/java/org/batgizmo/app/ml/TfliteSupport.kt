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
import android.os.SystemClock
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import timber.log.Timber
import java.io.File
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.exp

/** Normalize `base/../child` style asset or relative paths. */
fun resolveRelativePath(baseDir: String, relative: String): String {
    val joined = if (relative.startsWith("/")) {
        relative.trimStart('/')
    } else {
        listOf(baseDir.trimEnd('/'), relative.trimStart('/'))
            .filter { it.isNotEmpty() }
            .joinToString("/")
    }
    val stack = ArrayDeque<String>()
    for (part in joined.split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> if (stack.isNotEmpty()) stack.removeLast()
            else -> stack.addLast(part)
        }
    }
    return stack.joinToString("/")
}

fun openUtf8Resource(assets: AssetManager, root: ModelResourceRoot, relativePath: String): String {
    return when (root) {
        is ModelResourceRoot.Assets -> {
            val path = resolveRelativePath(root.baseAssetDir, relativePath)
            assets.open(path).bufferedReader().use { it.readText() }
        }
        is ModelResourceRoot.Files -> {
            val file = File(root.baseDir, relativePath).canonicalFile
            require(file.path.startsWith(root.baseDir.canonicalFile.path)) {
                "Path escapes model root: $relativePath"
            }
            file.readText()
        }
    }
}

/** True when [relativePath] exists under [root]. */
fun utf8ResourceExists(
    assets: AssetManager,
    root: ModelResourceRoot,
    relativePath: String,
): Boolean {
    return when (root) {
        is ModelResourceRoot.Assets -> {
            val path = resolveRelativePath(root.baseAssetDir, relativePath)
            try {
                assets.open(path).close()
                true
            } catch (_: Exception) {
                false
            }
        }
        is ModelResourceRoot.Files -> {
            val file = File(root.baseDir, relativePath).canonicalFile
            file.path.startsWith(root.baseDir.canonicalFile.path) && file.isFile
        }
    }
}

/**
 * Sibling export metadata for a TFLite file: `model.tflite` → `model.export.json`.
 */
fun exportJsonRelativePath(modelRelative: String): String {
    val slash = modelRelative.lastIndexOf('/')
    val dir = if (slash >= 0) modelRelative.substring(0, slash + 1) else ""
    val name = if (slash >= 0) modelRelative.substring(slash + 1) else modelRelative
    val stem = if (name.endsWith(".tflite")) name.removeSuffix(".tflite") else name
    return dir + stem + ".export.json"
}

fun loadMappedModelBuffer(
    assets: AssetManager,
    root: ModelResourceRoot,
    relativePath: String,
): MappedByteBuffer {
    return when (root) {
        is ModelResourceRoot.Assets -> {
            val path = resolveRelativePath(root.baseAssetDir, relativePath)
            assets.openFd(path).use { afd ->
                FileInputStream(afd.fileDescriptor).channel.use { channel ->
                    channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                }
            }
        }
        is ModelResourceRoot.Files -> {
            val file = File(root.baseDir, relativePath).canonicalFile
            require(file.path.startsWith(root.baseDir.canonicalFile.path)) {
                "Path escapes model root: $relativePath"
            }
            FileInputStream(file).channel.use { channel ->
                channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size())
            }
        }
    }
}

/**
 * Sums TFLite wall time per model path and, about every ten seconds, logs the
 * average milliseconds per call in that window for every model that ran.
 */
private object TfliteRunTiming {
    private const val WINDOW_MS = 10_000L

    private class Bucket {
        var sumMs: Long = 0
        var count: Int = 0
        var device: String = ""
    }

    private val buckets = LinkedHashMap<String, Bucket>()
    private var windowStartMs = 0L

    fun record(modelPath: String, device: String, wallMs: Long) {
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (windowStartMs == 0L) {
                windowStartMs = now
            } else if (now - windowStartMs >= WINDOW_MS) {
                flushLocked()
                windowStartMs = now
            }
            val bucket = buckets.getOrPut(modelPath) { Bucket() }
            bucket.sumMs += wallMs
            bucket.count += 1
            bucket.device = device
        }
    }

    private fun flushLocked() {
        if (buckets.isEmpty()) return
        for ((path, bucket) in buckets) {
            if (bucket.count == 0) continue
            val avgMs = bucket.sumMs.toDouble() / bucket.count
            Timber.i(
                "CompiledModel[$path]: tflite ${bucket.device} " +
                    "avg ${"%.1f".format(avgMs)} ms/call (${bucket.count} calls)"
            )
        }
        buckets.clear()
    }
}

/**
 * A compiled model plus the buffers used for every run.
 *
 * Live and viewer inference both open models through [openCompiledSession].
 * [close] releases the buffers, then the compiled model.
 */
class CompiledModelSession(
    private val compiled: CompiledModel,
    private val inputs: List<TensorBuffer>,
    private val outputs: List<TensorBuffer>,
    val inputShapes: List<IntArray>,
    val outputShapes: List<IntArray>,
    val outputNames: List<String>,
    val inputDataType: DataType,
    val outputDataTypes: List<DataType>,
    val onGpu: Boolean,
    private val modelPath: String,
) : AutoCloseable {
    /** Run one input tensor and return each output as a flat float array. */
    fun run(input: FloatArray): List<FloatArray> = run(input, outputs.indices.toSet())

    /**
     * Run one input tensor and copy back only the outputs in
     * [readOutputIndices]. Every other entry is an empty array.
     */
    fun run(input: FloatArray, readOutputIndices: Set<Int>): List<FloatArray> {
        require(readOutputIndices.all { it in outputs.indices }) {
            "output indices $readOutputIndices out of range for ${outputs.size} outputs"
        }
        val inputStartedNs = System.nanoTime()
        inputs[0].writeFloat(input)
        val runStartedNs = System.nanoTime()
        val startedMs = SystemClock.elapsedRealtime()
        compiled.run(inputs, outputs)
        val wallMs = SystemClock.elapsedRealtime() - startedMs
        val outputStartedNs = System.nanoTime()
        TfliteRunTiming.record(modelPath, deviceName, wallMs)
        val result = outputs.mapIndexed { index, buffer ->
            if (index in readOutputIndices) buffer.readFloat() else FloatArray(0)
        }
        lastRunTimings = RunTimings(
            inputCopyNs = runStartedNs - inputStartedNs,
            runNs = outputStartedNs - runStartedNs,
            outputCopyNs = System.nanoTime() - outputStartedNs,
        )
        return result
    }

    /**
     * Phase times of the most recent [run]: writing the input tensor,
     * calling [CompiledModel.run], and waiting for / reading back the
     * requested outputs. On the GPU, [CompiledModel.run] only queues work
     * and [TensorBuffer.readFloat] waits until it finishes. Zero before
     * the first run.
     */
    var lastRunTimings: RunTimings = RunTimings(0L, 0L, 0L)
        private set

    /** Nanoseconds spent in each phase of one [run]. */
    class RunTimings(
        val inputCopyNs: Long,
        val runNs: Long,
        val outputCopyNs: Long,
    )

    /** `GPU+CPU` or `CPU`, whichever the model compiled for. */
    val deviceName: String get() = if (onGpu) "GPU+CPU" else "CPU"

    override fun close() {
        for (buffer in inputs) buffer.close()
        for (buffer in outputs) buffer.close()
        compiled.close()
    }
}

/**
 * Compile [relativePath] for inference.
 *
 * When [onGpu] is true, the GPU and CPU accelerators are requested together.
 * Ops OpenCL cannot run stay on the CPU. If the device cannot compile for
 * the GPU at all, the same file is compiled for the CPU. When [onGpu] is
 * false, the file is compiled for the CPU only. [concreteInputShape] is
 * applied while reading tensor metadata when the file still has a dynamic
 * dimension.
 */
fun openCompiledSession(
    assets: AssetManager,
    root: ModelResourceRoot,
    relativePath: String,
    numThreads: Int,
    concreteInputShape: IntArray? = null,
    onGpu: Boolean = true,
): CompiledModelSession {
    val resolvedPath = resolvedModelPath(root, relativePath)
    val meta = readTensorMeta(assets, root, relativePath, numThreads, concreteInputShape)
    var compiledOnGpu = onGpu
    val compiled = if (!onGpu) {
        compileModel(assets, root, relativePath, cpuOptions(numThreads))
    } else {
        try {
            compileModel(assets, root, relativePath, gpuOptions(numThreads))
        } catch (e: Exception) {
            compiledOnGpu = false
            Timber.w(e, "CompiledModel GPU unavailable for $resolvedPath; using CPU")
            compileModel(assets, root, relativePath, cpuOptions(numThreads))
        }
    }
    return try {
        val inputs = compiled.createInputBuffers()
        val outputs = compiled.createOutputBuffers()
        val device = if (compiledOnGpu) "GPU+CPU" else "CPU"
        Timber.i("CompiledModel loaded $resolvedPath on $device")
        CompiledModelSession(
            compiled = compiled,
            inputs = inputs,
            outputs = outputs,
            inputShapes = meta.inputShapes,
            outputShapes = meta.outputShapes,
            outputNames = meta.outputNames,
            inputDataType = meta.inputDataType,
            outputDataTypes = meta.outputDataTypes,
            onGpu = compiledOnGpu,
            modelPath = resolvedPath,
        )
    } catch (t: Throwable) {
        compiled.close()
        throw t
    }
}

private fun gpuOptions(numThreads: Int): CompiledModel.Options {
    return CompiledModel.Options(Accelerator.GPU, Accelerator.CPU).apply {
        cpuOptions = CompiledModel.CpuOptions(numThreads = numThreads)
    }
}

private fun cpuOptions(numThreads: Int): CompiledModel.Options {
    return CompiledModel.Options(Accelerator.CPU).apply {
        cpuOptions = CompiledModel.CpuOptions(numThreads = numThreads)
    }
}

private fun compileModel(
    assets: AssetManager,
    root: ModelResourceRoot,
    relativePath: String,
    options: CompiledModel.Options,
): CompiledModel {
    return when (root) {
        is ModelResourceRoot.Assets -> CompiledModel.create(
            assets,
            resolveRelativePath(root.baseAssetDir, relativePath),
            options,
        )
        is ModelResourceRoot.Files -> {
            val file = canonicalPackFile(root, relativePath)
            CompiledModel.create(file.path, options)
        }
    }
}

private data class TensorMeta(
    val inputShapes: List<IntArray>,
    val outputShapes: List<IntArray>,
    val outputNames: List<String>,
    val inputDataType: DataType,
    val outputDataTypes: List<DataType>,
)

/** Read shapes and names with the CPU interpreter, then close it. */
private fun readTensorMeta(
    assets: AssetManager,
    root: ModelResourceRoot,
    relativePath: String,
    numThreads: Int,
    concreteInputShape: IntArray?,
): TensorMeta {
    val interpreter = Interpreter(
        loadMappedModelBuffer(assets, root, relativePath),
        Interpreter.Options().apply { setNumThreads(numThreads) },
    )
    try {
        interpreter.allocateTensors()
        if (concreteInputShape != null &&
            !interpreter.getInputTensor(0).shape().contentEquals(concreteInputShape)
        ) {
            interpreter.resizeInput(0, concreteInputShape)
            interpreter.allocateTensors()
        }
        val input = interpreter.getInputTensor(0)
        return TensorMeta(
            inputShapes = listOf(input.shape().copyOf()),
            outputShapes = List(interpreter.outputTensorCount) {
                interpreter.getOutputTensor(it).shape().copyOf()
            },
            outputNames = List(interpreter.outputTensorCount) {
                interpreter.getOutputTensor(it).name()
            },
            inputDataType = input.dataType(),
            outputDataTypes = List(interpreter.outputTensorCount) {
                interpreter.getOutputTensor(it).dataType()
            },
        )
    } finally {
        interpreter.close()
    }
}

private fun resolvedModelPath(root: ModelResourceRoot, relativePath: String): String {
    return when (root) {
        is ModelResourceRoot.Assets -> resolveRelativePath(root.baseAssetDir, relativePath)
        is ModelResourceRoot.Files -> canonicalPackFile(root, relativePath).path
    }
}

private fun canonicalPackFile(root: ModelResourceRoot.Files, relativePath: String): File {
    val file = File(root.baseDir, relativePath).canonicalFile
    require(file.path.startsWith(root.baseDir.canonicalFile.path)) {
        "Path escapes model root: $relativePath"
    }
    return file
}

/**
 * Open a TFLite file on the CPU interpreter.
 *
 * Used to check a pack's tensor shapes. Inference uses [openCompiledSession].
 */
fun createInterpreter(
    assets: AssetManager,
    root: ModelResourceRoot,
    relativePath: String,
    numThreads: Int,
): Interpreter {
    val resolvedPath = resolvedModelPath(root, relativePath)
    val options = Interpreter.Options().apply { setNumThreads(numThreads) }
    return Interpreter(loadMappedModelBuffer(assets, root, relativePath), options).also { interpreter ->
        interpreter.allocateTensors()
        val inputs = (0 until interpreter.inputTensorCount).joinToString("; ") { i ->
            val t = interpreter.getInputTensor(i)
            "in[$i] shape=${t.shape().contentToString()} type=${t.dataType()}"
        }
        val outputs = (0 until interpreter.outputTensorCount).joinToString("; ") { i ->
            val t = interpreter.getOutputTensor(i)
            "out[$i] shape=${t.shape().contentToString()} type=${t.dataType()}"
        }
        Timber.i("TFLite loaded $resolvedPath: $inputs | $outputs")
    }
}

/**
 * Map classifier logits to `[0, 1]` with a clipped sigmoid.
 * [sensitivity] is the negated slope (BirdNET convention; default `-1`).
 */
fun flatSigmoid(
    logits: FloatArray,
    sensitivity: Float = -1f,
): FloatArray {
    return FloatArray(logits.size) { i ->
        val x = logits[i].coerceIn(-15f, 15f)
        1f / (1f + exp(sensitivity * x))
    }
}
