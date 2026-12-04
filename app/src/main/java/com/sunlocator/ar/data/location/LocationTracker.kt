package com.sunlocator.ar.data.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.tasks.await

data class GpsFix(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double?,
    val accuracyMeters: Float?
)

/**
 * High-accuracy GNSS location provider wrapping FusedLocationProviderClient.
 */
class LocationTracker(context: Context) {

    private val client: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context.applicationContext)

    @SuppressLint("MissingPermission")
    suspend fun fetchFreshLocation(): GpsFix? {
        return try {
            val cts = CancellationTokenSource()
            val fresh: Location? = client.getCurrentLocation(
                Priority.PRIORITY_HIGH_ACCURACY,
                cts.token
            ).await()
            val loc = fresh ?: client.lastLocation.await()
            loc?.let {
                GpsFix(
                    latitude = it.latitude,
                    longitude = it.longitude,
                    altitudeMeters = if (it.hasAltitude()) it.altitude else null,
                    accuracyMeters = if (it.hasAccuracy()) it.accuracy else null
                )
            }
        } catch (_: Exception) {
            null
        }
    }
}
