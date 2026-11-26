package com.honor600.procam

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.honor600.procam.camera.Honor600CameraSessionManager
import com.honor600.procam.color.LogProfileEngine
import com.honor600.procam.color.LutEngine
import com.honor600.procam.databinding.ActivityMainBinding
import com.honor600.procam.gl.GlLutLogRenderer
import com.honor600.procam.hal.HighSpeed60FpsController
import com.honor600.procam.hal.Honor600HalReverseEngineer
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var halReverseEngineer: Honor600HalReverseEngineer
    private lateinit var fpsController: HighSpeed60FpsController
    private lateinit var sessionManager: Honor600CameraSessionManager
    private lateinit var glRenderer: GlLutLogRenderer

    private var discoveredSensors: List<Honor600HalReverseEngineer.SensorProfile> = emptyList()
    private var filteredLuts: List<LutEngine.BuiltInLut> = LutEngine.BuiltInLut.entries
    private var activeLut: LutEngine.BuiltInLut = LutEngine.BuiltInLut.MAGIC_LOG_TO_709
    private var isSplitCompareActive = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val camGranted = result[Manifest.permission.CAMERA] == true
        if (camGranted) {
            runHalDiscoveryAndStartCamera()
        } else {
            binding.tvHalStatusBanner.text =
                "Camera permission required to unlock Honor 600 60FPS HAL & ISP Tonemap"
        }
    }

    private val importCubeLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            loadCustomCubeFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        halReverseEngineer = Honor600HalReverseEngineer(this)
        fpsController = HighSpeed60FpsController(halReverseEngineer)

        sessionManager = Honor600CameraSessionManager(
            context = this,
            halReverseEngineer = halReverseEngineer,
            fpsController = fpsController,
            onStatusMessage = { msg ->
                runOnUiThread {
                    binding.tvHalStatusBanner.text = msg
                }
            },
            onFrameMetadataUpdate = { iso, expNs, fpsRangeStr ->
                runOnUiThread {
                    val shutterDenom = if (expNs > 0) (1_000_000_000L / expNs).coerceAtLeast(1) else 120
                    binding.tvExposureTelemetry.text = String.format(
                        Locale.US,
                        "1/%ds • ISO %d • AE %s",
                        shutterDenom,
                        iso,
                        fpsRangeStr
                    )
                }
            }
        )

        setupGlViewfinder()
        setupProControls()
        checkPermissionsAndInit()
    }

    private fun setupGlViewfinder() {
        binding.glSurfaceView.setEGLContextClientVersion(3)
        glRenderer = GlLutLogRenderer(
            glSurfaceView = binding.glSurfaceView,
            onSurfaceTextureReady = { st ->
                sessionManager.attachSurfaceTexture(st)
                runOnUiThread {
                    if (hasCameraPermission()) {
                        sessionManager.openCamera(sessionManager.activeCameraId)
                    }
                }
            },
            onFpsAndHistogramUpdate = { measuredFps, histBins ->
                runOnUiThread {
                    binding.tvLiveFpsBadge.text = String.format(
                        Locale.US,
                        "%.1f FPS",
                        measuredFps
                    )
                    binding.proWaveformView.updateTelemetry(
                        bins = histBins,
                        profile = sessionManager.activeLogProfile
                    )
                }
            }
        )
        binding.glSurfaceView.setRenderer(glRenderer)
        binding.glSurfaceView.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
    }

    private fun setupProControls() {
        // 1. Log Profile Spinner (12 Logarithmic & HDR Gamma Profiles)
        val logProfiles = LogProfileEngine.LogProfile.entries
        val logAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            logProfiles.map { "${it.shortTag} — ${it.displayName} (${it.dynamicRangeStops} Stops)" }
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerLogProfile.adapter = logAdapter
        binding.spinnerLogProfile.setSelection(LogProfileEngine.LogProfile.HONOR_MAGIC_LOG.ordinal)
        binding.spinnerLogProfile.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = logProfiles[position]
                sessionManager.activeLogProfile = selected
                glRenderer.setLogProfile(selected)
                sessionManager.updateLiveCameraParameters()
                binding.tvActiveLogBadge.text = selected.shortTag
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // 2. LUT Category Filter Chips + 25 Built-In 3D LUT Spinner
        val categories = listOf(
            null to "All 25 LUTs",
            LutEngine.LutCategory.HONOR_HARCOURT to "Harcourt",
            LutEngine.LutCategory.LOG_CONVERSION to "De-Log 709",
            LutEngine.LutCategory.FILM_EMULATION to "Film Stock",
            LutEngine.LutCategory.CREATIVE_CINEMA to "Cinema"
        )
        val catAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            categories.map { it.second }
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerLutCategory.adapter = catAdapter
        binding.spinnerLutCategory.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosenCat = categories[position].first
                populateLutSpinner(chosenCat)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        populateLutSpinner(null)

        // 3. LUT Intensity Slider (0%..100%)
        binding.seekBarLutIntensity.progress = 100
        binding.seekBarLutIntensity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                glRenderer.lutIntensity = progress / 100f
                binding.tvLutIntensityVal.text = "$progress%"
                binding.glSurfaceView.requestRender()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // 4. 60 FPS Unlock Mode Selector
        val fpsModes = HighSpeed60FpsController.FpsMode.entries
        val fpsAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            fpsModes.map { it.label }
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerFpsMode.adapter = fpsAdapter
        binding.spinnerFpsMode.setSelection(HighSpeed60FpsController.FpsMode.FPS_60_180DEG_SHUTTER.ordinal)
        binding.spinnerFpsMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                sessionManager.activeFpsMode = fpsModes[position]
                sessionManager.updateLiveCameraParameters()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // 5. Video Resolution Selector (4K60 / 2.5K60 / 1080p60)
        val resolutions = HighSpeed60FpsController.VideoResolution.entries
        val resAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            resolutions.map { "${it.label} • ${it.bitrateMbps}Mbps" }
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerResolution.adapter = resAdapter
        binding.spinnerResolution.setSelection(0)
        binding.spinnerResolution.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                sessionManager.activeResolution = resolutions[position]
                sessionManager.updateLiveCameraParameters()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // 6. Pro Manual Shutter & ISO Controls (with 1/120s 60fps 180-degree shutter lock preset)
        val shutterPresets = listOf(
            null to "Auto Shutter (60FPS Ceiling Lock)",
            8_333_333L to "1/120s (60FPS 180° Cinema Rule)",
            16_500_000L to "1/60s (Max 60FPS Frame Budget)",
            4_166_666L to "1/240s (Action Crisp)",
            2_000_000L to "1/500s (Daylight Fast)",
            1_000_000L to "1/1000s (Bright Sun)",
            20_833_333L to "1/48s (24FPS 180° Cinema)"
        )
        val shutterAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            shutterPresets.map { it.second }
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerShutter.adapter = shutterAdapter
        binding.spinnerShutter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                sessionManager.manualShutterNs = shutterPresets[position].first
                sessionManager.updateLiveCameraParameters()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val isoPresets = listOf(
            null to "Auto ISO",
            50 to "ISO 50 (Native Base)",
            100 to "ISO 100",
            200 to "ISO 200",
            400 to "ISO 400",
            800 to "ISO 800 (Magic-Log Native)",
            1600 to "ISO 1600",
            3200 to "ISO 3200",
            6400 to "ISO 6400"
        )
        val isoAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            isoPresets.map { it.second }
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerIso.adapter = isoAdapter
        binding.spinnerIso.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                sessionManager.manualIso = isoPresets[position].first
                sessionManager.updateLiveCameraParameters()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // 7. Cinema Monitoring Assist Buttons (Split Compare, Zebra 95%, False Color, Focus Peaking)
        binding.btnSplitCompare.setOnClickListener {
            isSplitCompareActive = !isSplitCompareActive
            glRenderer.splitWipePosition = if (isSplitCompareActive) 0.5f else 0.0f
            binding.btnSplitCompare.text = if (isSplitCompareActive) "50/50 SPLIT: ON" else "50/50 SPLIT"
            binding.glSurfaceView.requestRender()
        }

        binding.btnAssistMode.setOnClickListener {
            val modes = GlLutLogRenderer.AssistOverlayMode.entries
            val nextIdx = (glRenderer.assistOverlayMode.ordinal + 1) % modes.size
            val nextMode = modes[nextIdx]
            glRenderer.assistOverlayMode = nextMode
            binding.btnAssistMode.text = when (nextMode) {
                GlLutLogRenderer.AssistOverlayMode.NONE -> "ASSIST: OFF"
                GlLutLogRenderer.AssistOverlayMode.ZEBRA_95_IRE -> "ZEBRA 95%"
                GlLutLogRenderer.AssistOverlayMode.FALSE_COLOR_IRE -> "FALSE COLOR"
                GlLutLogRenderer.AssistOverlayMode.FOCUS_PEAKING -> "PEAKING"
            }
            binding.glSurfaceView.requestRender()
        }

        // 8. Import / Export .CUBE 3D LUT & HAL Reverse-Engineering Inspector Dialog
        binding.btnImportCube.setOnClickListener {
            importCubeLauncher.launch("*/*")
        }

        binding.btnExportCube.setOnClickListener {
            exportActiveLutToCubeFile()
        }

        binding.btnHalInspector.setOnClickListener {
            showHalReverseEngineeringDialog()
        }

        // 9. Record 60FPS Video & Capture Graded Photo Buttons
        binding.btnRecord60Fps.setOnClickListener {
            if (!sessionManager.isRecordingVideo) {
                val started = sessionManager.startRecordingVideo()
                if (started) {
                    binding.btnRecord60Fps.text = "■ STOP 60FPS REC"
                }
            } else {
                val path = sessionManager.stopRecordingVideo()
                binding.btnRecord60Fps.text = "● REC 60FPS"
                if (path != null) {
                    Toast.makeText(this, "Saved 60FPS Log Video: $path", Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.btnCapturePhoto.setOnClickListener {
            glRenderer.requestGradedPhotoSnapshot { bmp ->
                runOnUiThread {
                    val savedName = saveGradedBitmapToGallery(bmp)
                    Toast.makeText(
                        this,
                        "Saved LUT+Log Photo: $savedName",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun populateLutSpinner(categoryFilter: LutEngine.LutCategory?) {
        filteredLuts = if (categoryFilter == null) {
            LutEngine.BuiltInLut.entries
        } else {
            LutEngine.BuiltInLut.entries.filter {
                it == LutEngine.BuiltInLut.NONE || it.category == categoryFilter
            }
        }
        val lutAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            filteredLuts.map { "${it.shortName} — ${it.displayName}" }
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerLutPreset.adapter = lutAdapter
        val defaultIdx = filteredLuts.indexOf(activeLut).coerceAtLeast(0)
        binding.spinnerLutPreset.setSelection(defaultIdx)
        binding.spinnerLutPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val lut = filteredLuts[position]
                activeLut = lut
                glRenderer.setBuiltInLut(lut)
                binding.tvActiveLutBadge.text = lut.shortName
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun runHalDiscoveryAndStartCamera() {
        val report = halReverseEngineer.inspectCameraHal()
        discoveredSensors = report.sensors

        val sensorLabels = if (discoveredSensors.isNotEmpty()) {
            discoveredSensors.map { "[ID ${it.cameraId}] ${it.honorMarketingName}" }
        } else {
            listOf(
                "[ID 0] Honor 600 Main 200MP 1/1.4\" OIS (24mm)",
                "[ID 2] Honor 600 Ultrawide 12MP Macro AF (16mm)",
                "[ID 1] Honor 600 Front 50MP Portrait 4K60 (21mm)"
            )
        }

        val sensorAdapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            sensorLabels
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerSensorLens.adapter = sensorAdapter
        binding.spinnerSensorLens.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosenId = discoveredSensors.getOrNull(position)?.cameraId ?: position.toString()
                if (chosenId != sessionManager.activeCameraId) {
                    sessionManager.switchCameraSensor(chosenId)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        sessionManager.openCamera(discoveredSensors.firstOrNull()?.cameraId ?: "0")
    }

    private fun loadCustomCubeFromUri(uri: Uri) {
        try {
            contentResolver.openInputStream(uri)?.use { stream ->
                val cube = LutEngine.parseCubeFile(stream, "Imported .CUBE")
                glRenderer.setCustomCubeLut(cube)
                binding.tvActiveLutBadge.text = "${cube.title} (${cube.size}³)"
                Toast.makeText(
                    this,
                    "Loaded 3D LUT: ${cube.title} (${cube.size}x${cube.size}x${cube.size})",
                    Toast.LENGTH_SHORT
                ).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Failed to parse .cube file: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun exportActiveLutToCubeFile() {
        try {
            val cube = LutEngine.generate3DCube(activeLut, cubeSize = 33)
            val cubeText = LutEngine.exportToCubeFormat(cube)
            val dir = getExternalFilesDir(null) ?: filesDir
            val file = File(dir, "Honor600_${activeLut.id}_33x33x33.cube")
            file.writeText(cubeText)
            Toast.makeText(
                this,
                "Exported 33³ .CUBE LUT: ${file.absolutePath}",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Export error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveGradedBitmapToGallery(bitmap: Bitmap): String {
        val filename = "HONOR600_${sessionManager.activeLogProfile.shortTag}_${activeLut.id}_${System.currentTimeMillis()}.jpg"
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Honor600ProCam")
                }
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                contentResolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 98, out)
                }
            }
        } catch (_: Exception) {
        }
        return filename
    }

    private fun showHalReverseEngineeringDialog() {
        val report = halReverseEngineer.inspectCameraHal()
        AlertDialog.Builder(this)
            .setTitle("Honor 600 Camera2 HAL & Vendor Tag Dump")
            .setMessage(report.summaryLog)
            .setPositiveButton("Copy / Close", null)
            .show()
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkPermissionsAndInit() {
        if (hasCameraPermission()) {
            runHalDiscoveryAndStartCamera()
        } else {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO
                )
            )
        }
    }

    override fun onResume() {
        super.onResume()
        binding.glSurfaceView.onResume()
    }

    override fun onPause() {
        if (sessionManager.isRecordingVideo) {
            sessionManager.stopRecordingVideo()
        }
        sessionManager.closeCamera()
        binding.glSurfaceView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        sessionManager.stopBackgroundThread()
        super.onDestroy()
    }
}
