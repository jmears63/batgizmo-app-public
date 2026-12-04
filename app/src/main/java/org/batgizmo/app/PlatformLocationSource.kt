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
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import timber.log.Timber

/**
 * [LocationSource] backed by the plain Android [LocationManager]. This needs no Google Play
 * Services, so it works on de-Googled devices (e.g. ShiftOS lite).
 */
class PlatformLocationSource(private val context: Context) : LocationSource {
    private val locationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var listener: LocationListenerCompat? = null

    /** The first enabled provider in order of preference, or null if there is none. */
    private fun chooseProvider(): String? =
        PROVIDERS_IN_PREFERENCE_ORDER.firstOrNull {
            it in locationManager.allProviders && locationManager.isProviderEnabled(it)
        }

    @SuppressLint("MissingPermission")
    override fun requestOneTimeLocation(onLocation: (Location) -> Unit) {
        val provider = chooseProvider()
        if (provider == null) {
            Timber.w("No location provider is enabled")
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // getCurrentLocation delivers null on timeout or failure.
            locationManager.getCurrentLocation(
                provider, null, ContextCompat.getMainExecutor(context)
            ) { location: Location? -> if (location != null) onLocation(location) }
        } else {
            // getCurrentLocation doesn't exist before API 30:
            @Suppress("DEPRECATION")
            locationManager.requestSingleUpdate(
                provider, LocationListenerCompat { location -> onLocation(location) },
                Looper.getMainLooper()
            )
        }
    }

    @SuppressLint("MissingPermission")
    override fun startPeriodicUpdates(intervalMillis: Long, onLocation: (Location) -> Unit) {
        val provider = chooseProvider()
        if (provider == null) {
            Timber.w("No location provider is enabled")
            return
        }

        val request = LocationRequestCompat.Builder(intervalMillis)
            .setQuality(LocationRequestCompat.QUALITY_HIGH_ACCURACY)
            .setMinUpdateIntervalMillis(intervalMillis)
            .setMinUpdateDistanceMeters(0f)
            .build()

        val newListener = LocationListenerCompat { location -> onLocation(location) }
        listener = newListener

        LocationManagerCompat.requestLocationUpdates(
            locationManager, provider, request, newListener, Looper.getMainLooper()
        )
    }

    override fun stopPeriodicUpdates() {
        val active = listener ?: return
        listener = null
        if (ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            // Permission may have been revoked while updates were running.
            return
        }
        try {
            LocationManagerCompat.removeUpdates(locationManager, active)
        } catch (e: SecurityException) {
            Timber.w(e, "removeUpdates rejected after permission check")
        }
    }

    companion object {
        private val PROVIDERS_IN_PREFERENCE_ORDER =
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
    }
}
