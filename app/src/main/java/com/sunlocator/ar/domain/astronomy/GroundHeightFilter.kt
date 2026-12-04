package com.sunlocator.ar.domain.astronomy

import com.sunlocator.ar.domain.model.GroundHeightSource

data class ResolvedGroundHeight(
    val heightMeters: Float,
    val source: GroundHeightSource
)

/**
 * Low-pass filtered estimator for vertical distance from camera lens to real ground plane
 * (delta_h_ground in meters), combining ARCore horizontal plane detection, ARCore Depth
 * ground samples, and user-configured manual eye-height fallback.
 */
class GroundHeightFilter(
    private val planeAlpha: Float = 0.08f,
    private val depthAlpha: Float = 0.05f
) {
    var smoothedHeightMeters: Float? = null
        private set

    var detectedSource: GroundHeightSource? = null
        private set

    fun updateFromPlane(measuredDeltaHeightMeters: Float) {
        if (measuredDeltaHeightMeters !in MIN_VALID_PLANE_HEIGHT..MAX_VALID_PLANE_HEIGHT) return
        val prev = smoothedHeightMeters
        smoothedHeightMeters = if (prev == null) {
            measuredDeltaHeightMeters
        } else {
            prev + planeAlpha * (measuredDeltaHeightMeters - prev)
        }
        detectedSource = GroundHeightSource.ARCORE_PLANE
    }

    fun updateFromDepth(measuredDeltaHeightMeters: Float) {
        if (measuredDeltaHeightMeters !in MIN_VALID_DEPTH_HEIGHT..MAX_VALID_DEPTH_HEIGHT) return
        // Do not overwrite an already-locked ARCore plane with noisier depth samples
        if (detectedSource == GroundHeightSource.ARCORE_PLANE) return
        val prev = smoothedHeightMeters
        smoothedHeightMeters = if (prev == null) {
            measuredDeltaHeightMeters
        } else {
            prev + depthAlpha * (measuredDeltaHeightMeters - prev)
        }
        detectedSource = GroundHeightSource.ARCORE_DEPTH
    }

    fun resolve(
        enableAutoGroundDetection: Boolean,
        manualFallbackHeightMeters: Float,
        isArCoreActive: Boolean
    ): ResolvedGroundHeight {
        val safeManual = CoordinateMath.quantizeCameraHeightMeters(manualFallbackHeightMeters)
        if (!enableAutoGroundDetection || !isArCoreActive) {
            return ResolvedGroundHeight(safeManual, GroundHeightSource.MANUAL_FALLBACK)
        }
        val detected = smoothedHeightMeters
        val src = detectedSource
        return if (detected != null && src != null) {
            ResolvedGroundHeight(detected, src)
        } else {
            ResolvedGroundHeight(safeManual, GroundHeightSource.MANUAL_FALLBACK)
        }
    }

    fun reset() {
        smoothedHeightMeters = null
        detectedSource = null
    }

    companion object {
        const val MIN_VALID_PLANE_HEIGHT = 0.35f
        const val MAX_VALID_PLANE_HEIGHT = 3.00f
        const val MIN_VALID_DEPTH_HEIGHT = 0.45f
        const val MAX_VALID_DEPTH_HEIGHT = 2.60f
    }
}
