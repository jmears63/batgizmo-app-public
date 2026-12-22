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
import timber.log.Timber

/**
 * Compiles models ahead of use.
 *
 * LiteRT caches a compiled model after its first compile, so the first
 * compile is far slower than later ones. When that first compile happens
 * while live data is being displayed, the display visibly stutters. Compiling
 * here, at a moment of our choosing, moves that cost out of the live path.
 *
 * Every call blocks for as long as the compile takes: call from a background
 * thread.
 */
object MlPrecompiler {
    /**
     * Compile [descriptor] by opening it exactly as inference does, then
     * release it. Returns false, after logging the error, if it cannot be
     * compiled.
     */
    fun precompile(assets: AssetManager, descriptor: MlModelDescriptor): Boolean {
        // One compile at a time: concurrent ones, such as GenericBatNet and the
        // enabled classifiers at launch, would only slow each other down.
        synchronized(this) {
            return compile(assets, descriptor)
        }
    }

    private fun compile(assets: AssetManager, descriptor: MlModelDescriptor): Boolean {
        val startedMs = SystemClock.elapsedRealtime()
        return try {
            // Opening compiles every TFLite graph the model uses; closing frees it.
            MlCatalog.openModel(assets, descriptor).close()
            Timber.i(
                "MlPrecompiler: compiled ${descriptor.id} in " +
                    "${SystemClock.elapsedRealtime() - startedMs} ms"
            )
            true
        } catch (e: Exception) {
            Timber.e(e, "MlPrecompiler: failed to compile ${descriptor.id}")
            false
        }
    }

    /**
     * Compile each of [descriptors] in turn. Every one is attempted even if an
     * earlier one fails. Returns true only if all compiled.
     */
    fun precompileAll(assets: AssetManager, descriptors: List<MlModelDescriptor>): Boolean =
        descriptors.map { precompile(assets, it) }.all { it }
}
