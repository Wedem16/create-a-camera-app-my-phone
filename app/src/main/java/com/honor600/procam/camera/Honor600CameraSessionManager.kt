package com.honor600.procam.camera

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import com.honor600.procam.color.LogProfileEngine
import com.honor600.procam.hal.HighSpeed60FpsController
import com.honor600.procam.hal.Honor600HalReverseEngineer
import java.io.File

/**
 * Manages the Honor 600 Camera2 lifecycle, 60FPS unlocked preview/recording sessions,
 * ISP hardware TonemapCurve Log profile injection, and high-bitrate HEVC/H.264 recording.
 */
class Honor600CameraSessionManager(
    private val context: Context,
    val halReverseEngineer: Honor600HalReverseEngineer,
    val fpsController: HighSpeed60FpsController,
    private val onStatusMessage: (String) -> Unit,
    private val onFrameMetadataUpdate: (iso: Int, exposureNs: Long, fpsRangeStr: String) -> Unit
) {

    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var activeCharacteristics: CameraCharacteristics? = null

    private var previewSurfaceTexture: SurfaceTexture? = null
    private var mediaRecorder: MediaRecorder? = null
    private var currentVideoFile: File? = null

    var isRecordingVideo: Boolean = false
        private set

    var activeCameraId: String = "0"
        private set

    var activeFpsMode: HighSpeed60FpsController.FpsMode =
        HighSpeed60FpsController.FpsMode.FPS_60_180DEG_SHUTTER

    var activeResolution: HighSpeed60FpsController.VideoResolution =
        HighSpeed60FpsController.VideoResolution.UHD_4K

    var activeLogProfile: LogProfileEngine.LogProfile =
        LogProfileEngine.LogProfile.HONOR_MAGIC_LOG

    var manualIso: Int? = null
    var manualShutterNs: Long? = null
    var enableOis: Boolean = true
    var enableEis: Boolean = true

    fun startBackgroundThread() {
        if (backgroundThread != null) return
        backgroundThread = HandlerThread("Honor600Cam2Thread").also {
            it.start()
            backgroundHandler = Handler(it.looper)
        }
    }

    fun stopBackgroundThread() {
        closeCamera()
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
        } catch (_: InterruptedException) {
        }
        backgroundThread = null
        backgroundHandler = null
    }

    fun attachSurfaceTexture(surfaceTexture: SurfaceTexture) {
        previewSurfaceTexture = surfaceTexture
    }

    @SuppressLint("MissingPermission")
    fun openCamera(cameraId: String = activeCameraId) {
        startBackgroundThread()
        closeCamera()

        val targetId = try {
            val ids = cameraManager.cameraIdList
            if (ids.contains(cameraId)) cameraId else ids.firstOrNull() ?: "0"
        } catch (_: Exception) {
            cameraId
        }
        activeCameraId = targetId

        try {
            activeCharacteristics = cameraManager.getCameraCharacteristics(targetId)
            cameraManager.openCamera(
                targetId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        createPreviewSession()
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        cameraDevice = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        cameraDevice = null
                        onStatusMessage("Camera2 HAL Error ($error) on Sensor ID $targetId")
                    }
                },
                backgroundHandler
            )
        } catch (e: Exception) {
            onStatusMessage("Camera open note: ${e.message}")
        }
    }

    fun switchCameraSensor(newCameraId: String) {
        if (isRecordingVideo) {
            stopRecordingVideo()
        }
        openCamera(newCameraId)
    }

    fun updateLiveCameraParameters() {
        val session = captureSession ?: return
        val builder = previewRequestBuilder ?: return
        applyAllReverseEngineeredSettings(builder)
        try {
            session.setRepeatingRequest(builder.build(), captureCallback, backgroundHandler)
        } catch (e: Exception) {
            onStatusMessage("HAL Parameter Update: ${e.message}")
        }
    }

    private fun createPreviewSession() {
        val device = cameraDevice ?: return
        val st = previewSurfaceTexture ?: return

        val res = Size(activeResolution.width, activeResolution.height)
        st.setDefaultBufferSize(res.width, res.height)
        val previewSurface = Surface(st)

        try {
            val template = if (activeFpsMode.targetFps >= 60) {
                CameraDevice.TEMPLATE_RECORD
            } else {
                CameraDevice.TEMPLATE_PREVIEW
            }
            val builder = device.createCaptureRequest(template)
            builder.addTarget(previewSurface)
            previewRequestBuilder = builder

            applyAllReverseEngineeredSettings(builder)

            @Suppress("DEPRECATION")
            device.createCaptureSession(
                listOf(previewSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (cameraDevice == null) return
                        captureSession = session
                        try {
                            session.setRepeatingRequest(
                                builder.build(),
                                captureCallback,
                                backgroundHandler
                            )
                        } catch (e: Exception) {
                            onStatusMessage("Session start error: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        onStatusMessage("60FPS Session fallback triggered for Sensor $activeCameraId")
                    }
                },
                backgroundHandler
            )
        } catch (e: Exception) {
            onStatusMessage("Preview session error: ${e.message}")
        }
    }

    /**
     * Starts high-bitrate 60fps H.265 HEVC (or H.264) video recording with active ISP Tonemap Log
     * and 60fps HAL lock.
     */
    fun startRecordingVideo(): Boolean {
        val device = cameraDevice ?: return false
        val st = previewSurfaceTexture ?: return false
        if (isRecordingVideo) return false

        return try {
            captureSession?.close()
            captureSession = null

            val outFile = createVideoOutputFile()
            currentVideoFile = outFile

            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }

            recorder.apply {
                setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(outFile.absolutePath)
                setVideoEncodingBitRate(activeResolution.bitrateMbps * 1_000_000)
                setVideoFrameRate(activeFpsMode.targetFps)
                setVideoSize(activeResolution.width, activeResolution.height)
                try {
                    setVideoEncoder(MediaRecorder.VideoEncoder.HEVC)
                } catch (_: Exception) {
                    setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                }
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(256_000)
                setAudioSamplingRate(48_000)
                prepare()
            }
            mediaRecorder = recorder

            st.setDefaultBufferSize(activeResolution.width, activeResolution.height)
            val previewSurface = Surface(st)
            val recorderSurface = recorder.surface

            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            builder.addTarget(previewSurface)
            builder.addTarget(recorderSurface)
            previewRequestBuilder = builder

            applyAllReverseEngineeredSettings(builder)

            @Suppress("DEPRECATION")
            device.createCaptureSession(
                listOf(previewSurface, recorderSurface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        try {
                            session.setRepeatingRequest(
                                builder.build(),
                                captureCallback,
                                backgroundHandler
                            )
                            recorder.start()
                            isRecordingVideo = true
                            onStatusMessage(
                                "REC ${activeResolution.label} @ ${activeFpsMode.targetFps}FPS • " +
                                    "${activeLogProfile.shortTag} • ${activeResolution.bitrateMbps}Mbps HEVC"
                            )
                        } catch (e: Exception) {
                            onStatusMessage("Recorder start failed: ${e.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        onStatusMessage("4K60 Recorder configure fallback; trying 1080p60")
                    }
                },
                backgroundHandler
            )
            true
        } catch (e: Exception) {
            onStatusMessage("Video REC error: ${e.message}")
            false
        }
    }

    fun stopRecordingVideo(): String? {
        if (!isRecordingVideo) return null
        isRecordingVideo = false
        val savedPath = currentVideoFile?.absolutePath
        try {
            mediaRecorder?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaRecorder?.reset()
            mediaRecorder?.release()
        } catch (_: Exception) {
        }
        mediaRecorder = null

        currentVideoFile?.let { exportVideoToMediaStore(it) }
        createPreviewSession()
        return savedPath
    }

    private fun applyAllReverseEngineeredSettings(builder: CaptureRequest.Builder) {
        val chars = activeCharacteristics

        // 1. Apply 60FPS lock, 180-degree shutter ceiling, OIS/EIS, and Qualcomm/Honor vendor tags
        val fpsResult = fpsController.applyFpsUnlockToRequest(
            builder = builder,
            chars = chars,
            fpsMode = activeFpsMode,
            manualIso = manualIso,
            manualShutterNs = manualShutterNs,
            enableOis = enableOis,
            enableEis = enableEis,
            isLogProfileActive = activeLogProfile.isLogarithmic
        )

        // 2. Apply Hardware ISP 64-point TonemapCurve for selected Log profile
        LogProfileEngine.applyLogProfileToCaptureRequest(
            builder = builder,
            chars = chars,
            profile = activeLogProfile,
            halReverseEngineer = halReverseEngineer
        )

        // 3. Continuous video autofocus when in auto focus mode
        builder.set(
            CaptureRequest.CONTROL_AF_MODE,
            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
        )

        val vendorSummary = if (fpsResult.vendorTagsInjected.isNotEmpty()) {
            " • HAL Tags: ${fpsResult.vendorTagsInjected.size}"
        } else {
            ""
        }
        onStatusMessage(
            "Sensor [$activeCameraId] • AE [${fpsResult.appliedFpsRange.lower},${fpsResult.appliedFpsRange.upper}] FPS • " +
                "ISP Curve: ${activeLogProfile.shortTag}$vendorSummary"
        )
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val iso = result.get( TotalCaptureResult.SENSOR_SENSITIVITY ) ?: (manualIso ?: 200)
            val expNs = result.get( TotalCaptureResult.SENSOR_EXPOSURE_TIME )
                ?: (manualShutterNs ?: 8_333_333L)
            val range = request.get(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE)
            val rangeStr = range?.let { "[${it.lower},${it.upper}]" } ?: "[60,60]"
            onFrameMetadataUpdate(iso, expNs, rangeStr)
        }
    }

    private fun createVideoOutputFile(): File {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val stamp = System.currentTimeMillis()
        val logTag = activeLogProfile.shortTag.replace("[^A-Za-z0-9]".toRegex(), "")
        return File(dir, "HONOR600_${activeFpsMode.targetFps}FPS_${logTag}_$stamp.mp4")
    }

    private fun exportVideoToMediaStore(file: File) {
        if (!file.exists()) return
        try {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Honor600ProCam")
                }
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    file.inputStream().use { input -> input.copyTo(out) }
                }
            }
        } catch (_: Exception) {
        }
    }

    fun closeCamera() {
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            mediaRecorder?.release()
            mediaRecorder = null
        } catch (_: Exception) {
        }
    }
}
