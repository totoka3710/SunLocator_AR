package com.sunlocator.ar.data.network

import android.content.Context
import android.location.Geocoder
import android.os.Build
import com.sunlocator.ar.data.cache.LocationDataCache
import com.sunlocator.ar.data.settings.ApiKeyStorage
import com.sunlocator.ar.domain.model.GeoLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

data class GeoEnrichmentResult(
    val elevationMeters: Double,
    val placeName: String,
    val localZoneId: ZoneId
)

data class SearchLocationResult(
    val latitude: Double,
    val longitude: Double,
    val displayName: String
)

/**
 * Fetches Elevation, Reverse Geocoding (place name), and Local TimeZone for a coordinate,
 * backed by [LocationDataCache] (rounded to 4 decimal places ~11m) in cacheDir.
 * Gracefully degrades to Android Geocoder & longitude timezone fallback when DUMMY_KEY or offline.
 */
class GoogleGeoApiClient(
    private val context: Context,
    private val cache: LocationDataCache,
    private val apiKeyStorage: ApiKeyStorage
) {

    private val apiKey: String
        get() = apiKeyStorage.getEffectiveApiKey()

    private val hasValidApiKey: Boolean
        get() = apiKeyStorage.hasConfiguredApiKey()

    suspend fun enrichLocation(
        latitude: Double,
        longitude: Double,
        fallbackElevationMeters: Double = 0.0
    ): GeoEnrichmentResult = withContext(Dispatchers.IO) {
        val tempLoc = GeoLocation(latitude = latitude, longitude = longitude)
        val cacheKey = tempLoc.cacheKey()
        val cached = cache.get(cacheKey)

        var elevation = cached?.elevationMeters
        var placeName = cached?.placeName
        var zoneIdStr = cached?.timeZoneId

        if (elevation == null && hasValidApiKey) {
            elevation = fetchGoogleElevation(latitude, longitude)
        }
        if (placeName == null) {
            if (hasValidApiKey) {
                placeName = fetchGoogleReverseGeocode(latitude, longitude)
            }
            if (placeName.isNullOrBlank()) {
                placeName = fetchAndroidReverseGeocode(latitude, longitude)
            }
        }
        if (zoneIdStr == null && hasValidApiKey) {
            zoneIdStr = fetchGoogleTimeZone(latitude, longitude)
        }

        // Persist whatever we resolved into cacheDir
        if (elevation != null || !placeName.isNullOrBlank() || !zoneIdStr.isNullOrBlank()) {
            cache.put(cacheKey, elevation, placeName, zoneIdStr)
        }

        val resolvedZone = zoneIdStr?.let {
            runCatching { ZoneId.of(it) }.getOrNull()
        } ?: estimateLocalZoneId(latitude, longitude)

        val resolvedPlace = placeName ?: formatCoordinatesLabel(latitude, longitude)
        val resolvedElevation = elevation ?: fallbackElevationMeters

        GeoEnrichmentResult(
            elevationMeters = resolvedElevation,
            placeName = resolvedPlace,
            localZoneId = resolvedZone
        )
    }

    suspend fun searchPlace(query: String): SearchLocationResult? = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext null

        // Try direct lat,lon input first (e.g. "35.3606, 138.7274")
        val coordParts = trimmed.split(",", " ", "　").filter { it.isNotBlank() }
        if (coordParts.size == 2) {
            val lat = coordParts[0].toDoubleOrNull()
            val lon = coordParts[1].toDoubleOrNull()
            if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) {
                return@withContext SearchLocationResult(lat, lon, formatCoordinatesLabel(lat, lon))
            }
        }

        // Try Google Geocoding API when real key is set
        if (hasValidApiKey) {
            val googleResult = fetchGoogleForwardGeocode(trimmed)
            if (googleResult != null) return@withContext googleResult
        }

        // Fallback to Android Geocoder
        fetchAndroidForwardGeocode(trimmed)
    }

    private fun fetchGoogleElevation(lat: Double, lon: Double): Double? {
        val url = "https://maps.googleapis.com/maps/api/elevation/json?locations=$lat,$lon&key=$apiKey"
        val body = httpGet(url) ?: return null
        return runCatching {
            val json = JSONObject(body)
            if (json.optString("status") == "OK") {
                val results = json.getJSONArray("results")
                if (results.length() > 0) results.getJSONObject(0).getDouble("elevation") else null
            } else {
                null
            }
        }.getOrNull()
    }

    private fun fetchGoogleReverseGeocode(lat: Double, lon: Double): String? {
        val url = "https://maps.googleapis.com/maps/api/geocode/json?latlng=$lat,$lon&language=ja&key=$apiKey"
        val body = httpGet(url) ?: return null
        return runCatching {
            val json = JSONObject(body)
            if (json.optString("status") != "OK") return null
            val results = json.getJSONArray("results")
            if (results.length() == 0) return null
            val first = results.getJSONObject(0)
            val components = first.optJSONArray("address_components")
            var prefecture: String? = null
            var city: String? = null
            var sublocality: String? = null
            if (components != null) {
                for (i in 0 until components.length()) {
                    val comp = components.getJSONObject(i)
                    val types = comp.optJSONArray("types") ?: continue
                    val typeSet = buildSet {
                        for (j in 0 until types.length()) add(types.getString(j))
                    }
                    when {
                        "administrative_area_level_1" in typeSet -> prefecture = comp.optString("long_name")
                        "locality" in typeSet -> city = comp.optString("long_name")
                        "sublocality_level_1" in typeSet -> sublocality = comp.optString("long_name")
                    }
                }
            }
            listOfNotNull(prefecture, city, sublocality)
                .joinToString("")
                .ifBlank { first.optString("formatted_address").take(28) }
        }.getOrNull()
    }

    private fun fetchGoogleForwardGeocode(query: String): SearchLocationResult? {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://maps.googleapis.com/maps/api/geocode/json?address=$encoded&language=ja&key=$apiKey"
        val body = httpGet(url) ?: return null
        return runCatching {
            val json = JSONObject(body)
            if (json.optString("status") != "OK") return null
            val results = json.getJSONArray("results")
            if (results.length() == 0) return null
            val first = results.getJSONObject(0)
            val loc = first.getJSONObject("geometry").getJSONObject("location")
            SearchLocationResult(
                latitude = loc.getDouble("lat"),
                longitude = loc.getDouble("lng"),
                displayName = first.optString("formatted_address", query)
            )
        }.getOrNull()
    }

    private fun fetchGoogleTimeZone(lat: Double, lon: Double): String? {
        val ts = System.currentTimeMillis() / 1000L
        val url = "https://maps.googleapis.com/maps/api/timezone/json?location=$lat,$lon&timestamp=$ts&key=$apiKey"
        val body = httpGet(url) ?: return null
        return runCatching {
            val json = JSONObject(body)
            if (json.optString("status") == "OK") {
                json.optString("timeZoneId").ifBlank { null }
            } else {
                null
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private suspend fun fetchAndroidReverseGeocode(lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.JAPANESE)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocation(lat, lon, 1) { addresses ->
                        val addr = addresses.firstOrNull()
                        val label = listOfNotNull(addr?.adminArea, addr?.locality, addr?.subLocality)
                            .distinct()
                            .joinToString("")
                            .ifBlank { addr?.featureName }
                        if (cont.isActive) cont.resume(label)
                    }
                }
            } else {
                val addr = geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
                listOfNotNull(addr?.adminArea, addr?.locality, addr?.subLocality)
                    .distinct()
                    .joinToString("")
                    .ifBlank { addr?.featureName }
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun fetchAndroidForwardGeocode(query: String): SearchLocationResult? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.JAPANESE)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    geocoder.getFromLocationName(query, 1) { addresses ->
                        val addr = addresses.firstOrNull()
                        val res = addr?.let {
                            SearchLocationResult(
                                latitude = it.latitude,
                                longitude = it.longitude,
                                displayName = it.getAddressLine(0) ?: query
                            )
                        }
                        if (cont.isActive) cont.resume(res)
                    }
                }
            } else {
                val addr = geocoder.getFromLocationName(query, 1)?.firstOrNull()
                addr?.let {
                    SearchLocationResult(
                        latitude = it.latitude,
                        longitude = it.longitude,
                        displayName = it.getAddressLine(0) ?: query
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(urlString: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun estimateLocalZoneId(lat: Double, lon: Double): ZoneId {
        // Japan region quick match
        if (lat in 20.0..46.0 && lon in 122.0..154.0) {
            return ZoneId.of("Asia/Tokyo")
        }
        val offsetHours = (lon / 15.0).roundToInt().coerceIn(-12, 14)
        return ZoneId.ofOffset("UTC", ZoneOffset.ofHours(offsetHours))
    }

    companion object {
        fun formatCoordinatesLabel(lat: Double, lon: Double): String {
            val ns = if (lat >= 0) "N" else "S"
            val ew = if (lon >= 0) "E" else "W"
            return String.format(Locale.US, "%.4f°%s, %.4f°%s", abs(lat), ns, abs(lon), ew)
        }
    }
}
