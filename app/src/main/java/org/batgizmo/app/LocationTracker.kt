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

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.app.ActivityCompat
import timber.log.Timber
import uk.org.gimell.batgimzoapp.BuildConfig

/** A provider of device location fixes. Callers must hold the location permission. */
interface LocationSource {
    /** Request a single fix, delivered to [onLocation] if one is obtained. */
    fun requestOneTimeLocation(onLocation: (Location) -> Unit)

    /** Start delivering fixes to [onLocation] about every [intervalMillis]. */
    fun startPeriodicUpdates(intervalMillis: Long, onLocation: (Location) -> Unit)

    fun stopPeriodicUpdates()
}

/**
 * Delivers location fixes to [onLocationUpdate].
 *
 * Uses the Google Play Services fused provider when it is available, otherwise falls back to
 * the platform LocationManager, so that the app also works on devices without Google Play
 * Services. The source is chosen lazily on first use.
 */
class LocationTracker(
    private val context: Context,
    private val onLocationUpdate: (Location) -> Unit
) {
    private val source: LocationSource by lazy {
        if (FusedLocationSource.isAvailable(context)) {
            Timber.i("Using Google Play Services fused location")
            FusedLocationSource(context)
        } else {
            Timber.i("Google Play Services unavailable; using platform LocationManager")
            PlatformLocationSource(context)
        }
    }
    private var updating = false

    fun requestOneTimeLocation() {
        if (!hasPermission())
            return

        if (BuildConfig.DEBUG)
            Timber.d("Requesting one off location")

        source.requestOneTimeLocation(onLocationUpdate)
    }

    fun startPeriodicUpdates(intervalMillis: Long = TEN_MINUTES_MS) {
        if (updating || !hasPermission())
            return

        // Fresh fix now; then refresh on the long interval while live.
        requestOneTimeLocation()

        if (BuildConfig.DEBUG)
            Timber.d("Starting periodic location updates (interval=${intervalMillis}ms)")

        updating = true
        source.startPeriodicUpdates(intervalMillis, onLocationUpdate)
    }

    fun stopPeriodicUpdates() {
        if (!updating)
            return

        if (BuildConfig.DEBUG)
            Timber.d("Stopping periodic location updates")
        source.stopPeriodicUpdates()
        updating = false
    }

    private fun hasPermission(): Boolean {
        return ActivityCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val TEN_MINUTES_MS = 10 * 60 * 1000L
    }
}
