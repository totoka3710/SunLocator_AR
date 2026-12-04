package com.sunlocator.ar.data.cache

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class CachedGeoData(
    val elevationMeters: Double?,
    val placeName: String?,
    val timeZoneId: String?,
    val cachedAtMillis: Long
)

/**
 * Local file cache stored in [Context.getCacheDir] so the user can clear it anytime
 * via Android OS Settings -> App Info -> Clear Cache (per specification section 3.3).
 * Keys are rounded to 4 decimal places (~11m grid) to avoid duplicate API requests.
 */
class LocationDataCache(context: Context) {

    private val cacheDir = File(context.cacheDir, "sunlocator_api_cache").apply {
        if (!exists()) mkdirs()
    }

    suspend fun get(cacheKey: String): CachedGeoData? = withContext(Dispatchers.IO) {
        val file = File(cacheDir, "loc_$cacheKey.json")
        if (!file.exists()) return@withContext null
        try {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val cachedAt = json.optLong("cachedAtMillis", 0L)
            if (System.currentTimeMillis() - cachedAt > CACHE_TTL_MILLIS) {
                file.delete()
                return@withContext null
            }
            CachedGeoData(
                elevationMeters = if (json.has("elevationMeters") && !json.isNull("elevationMeters")) {
                    json.getDouble("elevationMeters")
                } else {
                    null
                },
                placeName = json.optString("placeName", "").ifBlank { null },
                timeZoneId = json.optString("timeZoneId", "").ifBlank { null },
                cachedAtMillis = cachedAt
            )
        } catch (_: Exception) {
            null
        }
    }

    suspend fun put(
        cacheKey: String,
        elevationMeters: Double?,
        placeName: String?,
        timeZoneId: String?
    ) = withContext(Dispatchers.IO) {
        try {
            val file = File(cacheDir, "loc_$cacheKey.json")
            val existing = if (file.exists()) {
                runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
            } else {
                null
            } ?: JSONObject()

            if (elevationMeters != null) existing.put("elevationMeters", elevationMeters)
            if (!placeName.isNullOrBlank()) existing.put("placeName", placeName)
            if (!timeZoneId.isNullOrBlank()) existing.put("timeZoneId", timeZoneId)
            existing.put("cachedAtMillis", System.currentTimeMillis())

            file.writeText(existing.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
            // Cache write failures are non-fatal
        }
    }

    companion object {
        private const val CACHE_TTL_MILLIS = 30L * 24L * 60L * 60L * 1000L // 30 days
    }
}
