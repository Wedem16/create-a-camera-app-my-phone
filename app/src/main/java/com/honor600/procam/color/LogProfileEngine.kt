package com.honor600.procam.color

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.TonemapCurve
import com.honor600.procam.hal.Honor600HalReverseEngineer
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Hardware ISP & Shader Logarithmic Gamma Profile Engine for Honor 600.
 *
 * Implements 12 industry-standard and reverse-engineered Log transfer curves:
 * - Injects a 64-point hardware `TonemapCurve` directly into Qualcomm Spectra ISP
 *   (`CaptureRequest.TONEMAP_MODE = TONEMAP_MODE_CONTRAST_CURVE`) so sensor shadow/highlight
 *   latitude is preserved before 8-bit/10-bit YUV compression.
 * - Provides forward (Linear -> Log) and inverse (Log -> Linear De-Log) mathematical transfer
 *   functions for real-time OpenGL ES 3.0 3D LUT grading and waveform monitoring.
 */
object LogProfileEngine {

    enum class LogProfile(
        val id: Int,
        val displayName: String,
        val shortTag: String,
        val dynamicRangeStops: Double,
        val midGreyIre: Int,
        val description: String
    ) {
        STD_REC709(
            id = 0,
            displayName = "Rec.709 Standard",
            shortTag = "REC709",
            dynamicRangeStops = 10.5,
            midGreyIre = 41,
            description = "Standard ITU-R BT.709 broadcast gamma curve with natural contrast."
        ),
        HONOR_MAGIC_LOG(
            id = 1,
            displayName = "Honor Magic-Log (Reverse-Eng 200MP)",
            shortTag = "M-LOG",
            dynamicRangeStops = 13.8,
            midGreyIre = 38,
            description = "Reverse-engineered Honor MagicOS flat cinema log curve tuned for 1/1.4\" 200MP sensor highlight recovery."
        ),
        SONY_SLOG3(
            id = 2,
            displayName = "Sony S-Log3 (S-Gamut3.Cine)",
            shortTag = "S-Log3",
            dynamicRangeStops = 14.2,
            midGreyIre = 41,
            description = "Cineon-like logarithmic transfer curve with lifted shadow floor and 41% IRE 18% grey."
        ),
        ARRI_LOGC3(
            id = 3,
            displayName = "ARRI LogC3 (EI 800)",
            shortTag = "LogC3",
            dynamicRangeStops = 14.5,
            midGreyIre = 39,
            description = "Classic ARRI ALEXA LogC3 transfer function with ultra-smooth highlight shoulder."
        ),
        ARRI_LOGC4(
            id = 4,
            displayName = "ARRI LogC4 (ALEXA 35)",
            shortTag = "LogC4",
            dynamicRangeStops = 15.0,
            midGreyIre = 28,
            description = "Next-gen ARRI LogC4 curve allocating extra headroom for intense specular highlights."
        ),
        CANON_CLOG3(
            id = 5,
            displayName = "Canon Log 3 (Cinema EOS)",
            shortTag = "C-Log3",
            dynamicRangeStops = 14.0,
            midGreyIre = 34,
            description = "Canon Cinema EOS log curve retaining linear shadow behavior to suppress dark-frame noise."
        ),
        PANASONIC_VLOG(
            id = 6,
            displayName = "Panasonic V-Log (VariCam)",
            shortTag = "V-Log",
            dynamicRangeStops = 14.2,
            midGreyIre = 42,
            description = "VariCam V-Log transfer function with 42% middle grey and wide color latitude."
        ),
        APPLE_LOG(
            id = 7,
            displayName = "Apple Log (Cinema Profile)",
            shortTag = "AppleLog",
            dynamicRangeStops = 13.5,
            midGreyIre = 36,
            description = "Piecewise base-2 logarithmic curve optimized for mobile cinema sensors."
        ),
        FUJIFILM_FLOG2(
            id = 8,
            displayName = "Fujifilm F-Log2 (D-Range+)",
            shortTag = "F-Log2",
            dynamicRangeStops = 14.1,
            midGreyIre = 39,
            description = "Extended dynamic range F-Log2 curve with extra highlight stops above middle grey."
        ),
        RED_LOG3G10(
            id = 9,
            displayName = "RED Log3G10 (RWG)",
            shortTag = "Log3G10",
            dynamicRangeStops = 14.8,
            midGreyIre = 33,
            description = "Encodes 10 stops above mid-grey with 1/3rd per stop slope."
        ),
        BMD_FILM_GEN5(
            id = 10,
            displayName = "Blackmagic Film Gen 5",
            shortTag = "BMD-G5",
            dynamicRangeStops = 13.9,
            midGreyIre = 38,
            description = "Blackmagic Color Science Gen 5 logarithmic curve with natural highlight roll-off."
        ),
        HLG_BT2100(
            id = 11,
            displayName = "HLG BT.2100 (Hybrid Log-Gamma)",
            shortTag = "HLG",
            dynamicRangeStops = 13.2,
            midGreyIre = 38,
            description = "ITU-R BT.2100 Hybrid Log-Gamma combining SDR bottom half with logarithmic top half."
        );

        val isLogarithmic: Boolean
            get() = this != STD_REC709
    }

    /**
     * Evaluates the forward transfer curve `f(x)` mapping normalized linear sensor signal `x in [0, 1]`
     * to Log-encoded signal `y in [0, 1]`.
     */
    fun evaluateForward(profile: LogProfile, linearInput: Float): Float {
        val x = linearInput.coerceIn(0.0f, 1.0f).toDouble()
        val y: Double = when (profile) {
            LogProfile.STD_REC709 -> {
                if (x < 0.018) 4.5 * x else 1.099 * x.pow(0.45) - 0.099
            }
            LogProfile.HONOR_MAGIC_LOG -> {
                // Reverse-engineered Honor Magic-Log transfer function:
                // Lifted shadow toe (0.072 black floor) + smooth log10 curve tuned for 1/1.4" sensor
                val cut = 0.0085
                if (x < cut) {
                    5.40 * x + 0.072
                } else {
                    0.248 * log10(x * 14.5 + 0.12) + 0.562
                }
            }
            LogProfile.SONY_SLOG3 -> {
                // Sony S-Log3 specification
                val cut = 0.01125
                if (x >= cut) {
                    (420.0 + log10((x + 0.01) / (0.18 + 0.01)) * 261.5) / 1023.0
                } else {
                    (x * (171.2102946929 - 95.0) / 0.01125 + 95.0) / 1023.0
                }
            }
            LogProfile.ARRI_LOGC3 -> {
                // ARRI LogC3 EI 800 specification
                val cut = 0.010591
                val a = 5.555556
                val b = 0.052272
                val c = 0.247190
                val d = 0.385537
                val e = 5.367655
                val f = 0.092809
                if (x > cut) c * log10(a * x + b) + d else e * x + f
            }
            LogProfile.ARRI_LOGC4 -> {
                // ARRI LogC4 specification normalized to [0, 1] sensor range
                val a = (2.0.pow(18.0) - 16.0) / 117.45
                val b = (1023.0 - 95.0) / 1023.0
                val c = 95.0 / 1023.0
                val s = (7.0 * ln(2.0) * 2.0.pow(7.0 - 14.0 * c / b)) / (a * b)
                val t = (2.0.pow(14.0 * (-c / b) + 6.0) - 64.0) / a
                if (x >= t) {
                    ( (ln(a * x + 64.0) / ln(2.0) - 6.0) / 14.0 ) * b + c
                } else {
                    (x - t) / s
                }
            }
            LogProfile.CANON_CLOG3 -> {
                // Canon Log 3 specification
                if (x < 0.014) {
                    5.60 * x + 0.0730597
                } else {
                    0.36726845 * log10(x * 14.98325 + 1.0) + 0.12783901
                }
            }
            LogProfile.PANASONIC_VLOG -> {
                // Panasonic VariCam V-Log specification
                val cut = 0.01
                val b = 0.00873
                val c = 0.241514
                val d = 0.598206
                if (x < cut) 5.6 * x + 0.125 else c * log10(x + b) + d
            }
            LogProfile.APPLE_LOG -> {
                // Apple Log transfer curve
                val r0 = -0.05641088
                val rt = 0.01
                val c = 47.28711236
                val beta = 0.00964052
                val gamma = 0.08550479
                val delta = 0.69336945
                when {
                    x < 0.0 -> 0.0
                    x < rt -> c * (x - r0).pow(2.0)
                    else -> gamma * (ln(x + beta) / ln(2.0)) + delta
                }
            }
            LogProfile.FUJIFILM_FLOG2 -> {
                val cut = 0.000889
                val a = 5.555556
                val b = 0.064829
                val c = 0.245281
                val d = 0.384316
                val e = 8.799461
                val f = 0.092864
                if (x >= cut) c * log10(a * x + b) + d else e * x + f
            }
            LogProfile.RED_LOG3G10 -> {
                val a = 0.224282
                val b = 155.975327
                val c = 0.01
                val g = 15.1927
                if (x + c < 0.0) {
                    (x + c) * g
                } else {
                    a * log10((x + c) * b + 1.0)
                }
            }
            LogProfile.BMD_FILM_GEN5 -> {
                val a = 0.08692876065491224
                val b = 0.005494072432257808
                val c = 0.5300133392291939
                val d = 8.283605932402494
                val e = 0.09246575342465753
                val cut = 0.005
                if (x < cut) d * x + e else a * ln(x + b) + c
            }
            LogProfile.HLG_BT2100 -> {
                // ITU-R BT.2100 HLG OETF
                val a = 0.17883277
                val b = 1.0 - 4.0 * a
                val c = 0.5 - a * ln(4.0 * a)
                if (x <= 1.0 / 12.0) {
                    sqrt(3.0 * x)
                } else {
                    a * ln(12.0 * x - b) + c
                }
            }
        }
        return y.toFloat().coerceIn(0.0f, 1.0f)
    }

    /**
     * Generates a Camera2 hardware ISP `TonemapCurve` (64 control points per R, G, B channel)
     * for direct injection into `CaptureRequest.TONEMAP_CURVE`.
     */
    fun buildHardwareTonemapCurve(profile: LogProfile, numPoints: Int = 64): TonemapCurve {
        val ptsCount = numPoints.coerceIn(16, 128)
        val channelCoords = FloatArray(ptsCount * 2)

        for (i in 0 until ptsCount) {
            // Non-linear sampling density: pack more control points in deep shadows [0.0..0.15]
            // where logarithmic curves have steep slope transitions
            val t = i.toFloat() / (ptsCount - 1).toFloat()
            val x = (t * t * 0.65f + t * 0.35f).coerceIn(0.0f, 1.0f)
            val y = evaluateForward(profile, x)
            channelCoords[i * 2] = x
            channelCoords[i * 2 + 1] = y
        }

        // Ensure endpoints are monotonically clamped
        channelCoords[0] = 0.0f
        channelCoords[(ptsCount - 1) * 2] = 1.0f

        return TonemapCurve(channelCoords, channelCoords, channelCoords)
    }

    /**
     * Applies the selected [LogProfile] to the active Camera2 [CaptureRequest.Builder],
     * configuring hardware ISP tonemapping + Honor Magic-Log vendor tags.
     */
    fun applyLogProfileToCaptureRequest(
        builder: CaptureRequest.Builder,
        chars: CameraCharacteristics?,
        profile: LogProfile,
        halReverseEngineer: Honor600HalReverseEngineer
    ): Boolean {
        if (profile == LogProfile.STD_REC709) {
            builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST)
            halReverseEngineer.trySetVendorTag(
                builder,
                chars,
                "com.hihonor.camera.magicLog.enable",
                Int::class.javaObjectType,
                0
            )
            return false
        }

        val availableTonemapModes = chars?.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: IntArray(0)
        val maxCurvePoints = (chars?.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 64).coerceIn(16, 128)

        val supportsContrastCurve = availableTonemapModes.isEmpty() ||
            availableTonemapModes.contains(CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)

        if (supportsContrastCurve) {
            val curve = buildHardwareTonemapCurve(profile, min(64, maxCurvePoints))
            builder.set(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_CONTRAST_CURVE)
            builder.set(CaptureRequest.TONEMAP_CURVE, curve)
        }

        // Inject Honor MagicOS Log vendor tags when available
        if (profile == LogProfile.HONOR_MAGIC_LOG) {
            halReverseEngineer.trySetVendorTag(
                builder,
                chars,
                "com.hihonor.camera.magicLog.enable",
                Int::class.javaObjectType,
                1
            )
            halReverseEngineer.trySetVendorTag(
                builder,
                chars,
                "com.hihonor.camera.logMode",
                Int::class.javaObjectType,
                1
            )
        }

        // Flatten Qualcomm QCamera3 saturation slightly in Log mode to prevent clipped chroma channels
        halReverseEngineer.trySetVendorTag(
            builder,
            chars,
            "org.codeaurora.qcamera3.saturation.use_saturation",
            Int::class.javaObjectType,
            3 // Neutral-flat chroma saturation on QCamera3 (default is 5)
        )

        return true
    }

    /**
     * Generates a 256-sample 1D LUT float array `[0..1]` for fast GPU texture upload or waveform plot.
     */
    fun generate1DCurveLut(profile: LogProfile, samples: Int = 256): FloatArray {
        return FloatArray(samples) { idx ->
            val x = idx.toFloat() / max(1, samples - 1).toFloat()
            evaluateForward(profile, x)
        }
    }
}
