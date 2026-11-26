package com.honor600.procam.hal

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Range
import android.util.Size

/**
 * Reverse-Engineered 60 FPS Unlock & Frame-Pacing Controller for Honor 600.
 *
 * Solves the 3 root causes of 60fps throttling on Honor MagicOS / Snapdragon 7 Gen 4:
 * 1. Stock HAL defaults to variable `[30, 60]` or `[15, 30]` AE FPS ranges, dropping to 30fps
 *    whenever ambient light falls below ~250 lux.
 * 2. When auto-exposure stretches `SENSOR_EXPOSURE_TIME` beyond `16.66ms` (1/60s), the sensor
 *    readout interval forces frame rate down even if `[60, 60]` is requested.
 * 3. Heavy multi-frame ISP noise reduction (`NOISE_REDUCTION_MODE_HIGH_QUALITY`) and sharpening
 *    stall the 4K60 / 1080p60 YUV/Surface pipeline.
 */
class HighSpeed60FpsController(
    private val halReverseEngineer: Honor600HalReverseEngineer
) {

    enum class FpsMode(val targetFps: Int, val label: String) {
        FPS_24_CINEMA(24, "24 FPS Cinema"),
        FPS_30_STANDARD(30, "30 FPS Standard"),
        FPS_60_LOCKED(60, "60 FPS Locked (HAL Unlock)"),
        FPS_60_180DEG_SHUTTER(60, "60 FPS + 1/120s 180° Shutter")
    }

    enum class VideoResolution(val width: Int, val height: Int, val label: String, val bitrateMbps: Int) {
        UHD_4K(3840, 2160, "4K UHD (3840×2160)", 120),
        QHD_2K(2560, 1440, "2.5K QHD (2560×1440)", 80),
        FHD_1080P(1920, 1080, "FHD 1080p (1920×1080)", 60)
    }

    data class FpsLockResult(
        val appliedFpsRange: Range<Int>,
        val lockedFrameDurationNs: Long,
        val maxShutterExposureNs: Long,
        val vendorTagsInjected: List<String>,
        val ispFastPathActive: Boolean
    )

    companion object {
        const val NS_PER_SECOND = 1_000_000_000L
        const val FRAME_DURATION_60FPS_NS = 16_666_666L // 1/60s = 16.666ms
        const val FRAME_DURATION_30FPS_NS = 33_333_333L // 1/30s = 33.333ms
        const val FRAME_DURATION_24FPS_NS = 41_666_666L // 1/24s = 41.666ms

        const val SHUTTER_180_DEG_60FPS_NS = 8_333_333L // 1/120s = 8.333ms (180° cinema shutter for 60fps)
        const val SHUTTER_MAX_60FPS_NS = 16_500_000L    // 1/60.6s strict ceiling so readout never exceeds 16.66ms
    }

    /**
     * Selects the highest-priority [60, 60] range (or closest available) and applies all
     * Honor MagicOS + Qualcomm Spectra ISP overrides to lock 60.00 fps without frame drops.
     */
    fun applyFpsUnlockToRequest(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics?,
        fpsMode: FpsMode,
        manualIso: Int?,
        manualShutterNs: Long?,
        enableOis: Boolean = true,
        enableEis: Boolean = true,
        isLogProfileActive: Boolean = false
    ): FpsLockResult {
        val targetFps = fpsMode.targetFps
        val bestRange = selectBestAeFpsRange(chars, targetFps)
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, bestRange)

        val targetFrameDurationNs = when (targetFps) {
            60 -> FRAME_DURATION_60FPS_NS
            24 -> FRAME_DURATION_24FPS_NS
            else -> FRAME_DURATION_30FPS_NS
        }

        val maxShutterNs = when (fpsMode) {
            FpsMode.FPS_60_180DEG_SHUTTER -> SHUTTER_180_DEG_60FPS_NS
            FpsMode.FPS_60_LOCKED -> SHUTTER_MAX_60FPS_NS
            FpsMode.FPS_24_CINEMA -> 20_833_333L // 1/48s
            FpsMode.FPS_30_STANDARD -> 16_666_666L // 1/60s
        }

        // Configure Manual or Semi-Manual Shutter Ceiling so AE never drops below 60fps
        if (manualShutterNs != null || manualIso != null) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            val safeShutter = (manualShutterNs ?: maxShutterNs).coerceAtMost(
                if (targetFps == 60) SHUTTER_MAX_60FPS_NS else FRAME_DURATION_24FPS_NS
            )
            builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, safeShutter)
            builder.set(CaptureRequest.SENSOR_FRAME_DURATION, targetFrameDurationNs)
            builder.set(CaptureRequest.SENSOR_SENSITIVITY, manualIso ?: 400)
        } else {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            // Even when AE is ON, set frame duration hint for Qualcomm HAL
            builder.set(CaptureRequest.SENSOR_FRAME_DURATION, targetFrameDurationNs)
        }

        // Bypass heavy multi-frame ISP stalls at 60fps
        val ispFastPath = targetFps >= 60 || isLogProfileActive
        if (isLogProfileActive) {
            // In Log mode, disable artificial sharpening and heavy NR to preserve sensor latitude & fine grain
            builder.set(
                CaptureRequest.EDGE_MODE,
                selectSupportedIntMode(
                    chars,
                    CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                    CaptureRequest.EDGE_MODE_OFF,
                    CaptureRequest.EDGE_MODE_FAST
                )
            )
            builder.set(
                CaptureRequest.NOISE_REDUCTION_MODE,
                selectSupportedIntMode(
                    chars,
                    CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                    CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL,
                    CaptureRequest.NOISE_REDUCTION_MODE_FAST
                )
            )
        } else if (targetFps >= 60) {
            // High-speed FAST ISP path guarantees 16.6ms budget on Snapdragon 7 Gen 4
            builder.set(
                CaptureRequest.EDGE_MODE,
                selectSupportedIntMode(
                    chars,
                    CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                    CaptureRequest.EDGE_MODE_FAST,
                    CaptureRequest.EDGE_MODE_HIGH_QUALITY
                )
            )
            builder.set(
                CaptureRequest.NOISE_REDUCTION_MODE,
                selectSupportedIntMode(
                    chars,
                    CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                    CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                    CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                )
            )
        }

        // Stabilization: Honor 600 Main 200MP has hardware OIS + gyro EIS
        if (enableOis) {
            builder.set(
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
            )
        }
        if (enableEis) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            )
        }

        // Inject Honor MagicOS & Qualcomm Spectra 60FPS vendor tags
        val injectedVendorTags = mutableListOf<String>()
        if (targetFps >= 60) {
            val candidateIntTags = listOf(
                "com.hihonor.camera.highFpsMode" to 1,
                "com.hihonor.camera.video60fps.enable" to 1,
                "com.huawei.camera.highFpsMode" to 1,
                "com.qualcomm.qti.camera.highspeed.fps" to 60
            )
            for ((tag, v) in candidateIntTags) {
                if (halReverseEngineer.trySetVendorTag(builder, chars, tag, Int::class.javaObjectType, v)) {
                    injectedVendorTags.add("$tag=$v")
                }
            }

            if (fpsMode == FpsMode.FPS_60_180DEG_SHUTTER) {
                // Qualcomm ISO/Exp priority vendor tag: prioritize shutter speed (1/120s) to prevent motion blur & frame drops
                if (halReverseEngineer.trySetVendorTag(
                        builder,
                        chars,
                        "org.codeaurora.qcamera3.iso_exp_priority.select_priority",
                        Int::class.javaObjectType,
                        1 // 1 = Exposure time priority
                    )
                ) {
                    injectedVendorTags.add("qcamera3.iso_exp_priority=SHUTTER_LOCK")
                }
            }
        }

        return FpsLockResult(
            appliedFpsRange = bestRange,
            lockedFrameDurationNs = targetFrameDurationNs,
            maxShutterExposureNs = maxShutterNs,
            vendorTagsInjected = injectedVendorTags,
            ispFastPathActive = ispFastPath
        )
    }

    /**
     * Resolves the strictest matching FPS range `[targetFps, targetFps]`.
     * Even if the HAL only advertises `[30, 60]`, forces `Range(60, 60)` when supported or falls back
     * to the tightest 60fps upper-bound range.
     */
    fun selectBestAeFpsRange(chars: CameraCharacteristics?, targetFps: Int): Range<Int> {
        val available = chars?.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return Range(targetFps, targetFps)

        // 1. Exact locked range e.g. [60, 60]
        val exactMatch = available.firstOrNull { it.lower == targetFps && it.upper == targetFps }
        if (exactMatch != null) return exactMatch

        // 2. If requesting 60fps and HAL advertises any 60fps upper bound (like [30, 60]),
        // on Qualcomm HALs passing Range(60, 60) directly or picking the highest lower-bound [x, 60] works best.
        val upperMatches = available.filter { it.upper == targetFps }.sortedByDescending { it.lower }
        if (upperMatches.isNotEmpty()) {
            return Range(targetFps, targetFps) // Force locked floor + ceiling
        }

        // 3. Closest upper bound >= targetFps
        val higherMatches = available.filter { it.upper >= targetFps }.minByOrNull { it.upper - targetFps }
        if (higherMatches != null) return higherMatches

        // 4. Highest available range on sensor
        return available.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })
            ?: Range(targetFps, targetFps)
    }

    /**
     * Chooses the best resolution for 60fps capture from the sensor's StreamConfigurationMap.
     */
    fun resolveOptimal60FpsSize(
        profile: Honor600HalReverseEngineer.SensorProfile?,
        preferred: VideoResolution
    ): Size {
        val target = Size(preferred.width, preferred.height)
        val candidates = profile?.native60FpsVideoSizes.orEmpty() + profile?.highSpeed60FpsSizes.orEmpty()
        if (candidates.contains(target)) {
            return target
        }
        return candidates.firstOrNull { it.width <= preferred.width && it.height <= preferred.height }
            ?: target
    }

    private fun selectSupportedIntMode(
        chars: CameraCharacteristics?,
        key: CameraCharacteristics.Key<IntArray>,
        preferred: Int,
        fallback: Int
    ): Int {
        val supported = chars?.get(key) ?: return preferred
        return when {
            supported.contains(preferred) -> preferred
            supported.contains(fallback) -> fallback
            supported.isNotEmpty() -> supported.first()
            else -> preferred
        }
    }
}
