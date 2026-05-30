package com.example.documentanalyzer

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.YuvImage
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.example.documentanalyzer.R
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// ──────────────────────────────────────────────────────────────────────────────
// Data model for aggregated frame analysis results
// ──────────────────────────────────────────────────────────────────────────────

data class FrameAnalysisResult(
    val edgeScore: Int = 0,
    val brightnessScore: Int = 0,
    val glareScore: Int = 0,
    val readabilityScore: Int = 0,
    val averageScore: Float = 0f,
    val corners: List<android.graphics.PointF>? = null
)

enum class BrightnessLevel { TOO_DARK, NORMAL, TOO_BRIGHT }

// ──────────────────────────────────────────────────────────────────────────────
// Overlay hint data class
// ──────────────────────────────────────────────────────────────────────────────

data class OverlayHint(
    val iconRes: Int,
    val title: String,
    val subtitle: String,
    val priority: Int          // lower = shown first when stacking
)

// ──────────────────────────────────────────────────────────────────────────────
// MainActivity
// ──────────────────────────────────────────────────────────────────────────────

class MainActivity : AppCompatActivity() {

    // ── SDK Instance ──────────────────────────────────────────────────────────
    private val analyzer = DocumentAnalyzer()

    // ── Views ─────────────────────────────────────────────────────────────────
    private lateinit var previewView: PreviewView
    private lateinit var overlayCard: View
    private lateinit var overlayIcon: ImageView
    private lateinit var overlayTitle: TextView
    private lateinit var overlaySubtitle: TextView
    private lateinit var overlayView: DocumentOverlayView
    private lateinit var captureButton: com.google.android.material.floatingactionbutton.FloatingActionButton

    // ── Camera ────────────────────────────────────────────────────────────────
    private lateinit var cameraExecutor: ExecutorService
    private var imageAnalysis: ImageAnalysis? = null
    private var currentResult: FrameAnalysisResult? = null
    private var isProcessingCapture = false

    // ── Coroutines ────────────────────────────────────────────────────────────
    private val frameFlow = MutableSharedFlow<Bitmap>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private val uiMutex = Mutex()
    private val analysisInFlight = AtomicBoolean(false)

    // ── Frame-rate throttle ───────────────────────────────────────────────────
    private var lastFrameTimeMs = 0L
    private val frameIntervalMs = 100L

    // ── Permission launcher ───────────────────────────────────────────────────
    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera() else showPermissionDeniedMessage()
        }

    // ──────────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ──────────────────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        bindViews()
        cameraExecutor = Executors.newSingleThreadExecutor()

        startAnalysisConsumer()

        if (hasCameraPermission()) startCamera() else requestCameraPermission()
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
    }

    private fun bindViews() {
        previewView   = findViewById(R.id.previewView)
        overlayCard   = findViewById(R.id.overlayCard)
        overlayIcon   = findViewById(R.id.overlayIcon)
        overlayTitle  = findViewById(R.id.overlayTitle)
        overlaySubtitle = findViewById(R.id.overlaySubtitle)
        overlayView   = findViewById(R.id.overlayView)
        captureButton = findViewById(R.id.captureButton)

        captureButton.setOnClickListener {
            // Manual capture still allowed for testing
            if (!isProcessingCapture) {
                isProcessingCapture = true
                captureDocument()
            }
        }
    }

    // ──────────────────────────────────────────────────────────────────────────
    // Camera setup (CameraX)
    // ──────────────────────────────────────────────────────────────────────────

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        handleImageProxy(imageProxy)
                    }
                }

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageAnalysis
                )
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun handleImageProxy(imageProxy: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            if (now - lastFrameTimeMs < frameIntervalMs) return
            lastFrameTimeMs = now

            val bitmap = imageProxy.toBitmap() ?: return
            frameFlow.tryEmit(bitmap)
        } finally {
            imageProxy.close()
        }
    }

    private fun startAnalysisConsumer() {
        lifecycleScope.launch {
            frameFlow.collectLatest { bitmap ->
                analyseFrameConcurrently(bitmap)
            }
        }
    }

    private suspend fun analyseFrameConcurrently(bitmap: Bitmap) {
        val result: FrameAnalysisResult = withContext(Dispatchers.Default) {
            // Call the SDK-oriented analyzer
            val sdkScore = analyzer.analyzeFrame(bitmap)

            val corners = sdkScore.corners
            val mappedCorners = corners?.map {
                val scaleX = overlayView.width.toFloat() / bitmap.width
                val scaleY = overlayView.height.toFloat() / bitmap.height
                val scale = Math.max(scaleX, scaleY)
                val offsetX = (overlayView.width - bitmap.width * scale) / 2f
                val offsetY = (overlayView.height - bitmap.height * scale) / 2f
                
                android.graphics.PointF(
                    it.x * scale + offsetX,
                    it.y * scale + offsetY
                )
            }

            FrameAnalysisResult(
                edgeScore = sdkScore.edgeScore,
                brightnessScore = sdkScore.brightnessScore,
                glareScore = sdkScore.glareScore,
                readabilityScore = sdkScore.readabilityScore,
                averageScore = sdkScore.averageScore,
                corners = mappedCorners
            )
        }

        withContext(Dispatchers.Main) {
            currentResult = result
            updateOverlay(result)
            checkAutoCapture(result)
        }
    }

    private fun checkAutoCapture(result: FrameAnalysisResult) {
        if (isProcessingCapture) return

        val isInFrame = result.corners?.let { pts ->
            pts.all { overlayView.guideRect.contains(it.x, it.y) }
        } ?: false

        // Convert FrameAnalysisResult back to SDK score for completeness check
        val sdkScore = DocumentAnalyzer.DocumentScore(
            edgeScore = result.edgeScore,
            brightnessScore = result.brightnessScore,
            glareScore = result.glareScore,
            readabilityScore = result.readabilityScore,
            averageScore = result.averageScore,
            corners = null
        )

        val isReady = isInFrame && analyzer.isComplete(sdkScore)
        overlayView.isReady = isReady

        if (isReady) {
            isProcessingCapture = true
            autoCaptureDocument()
        }
        
        updateCaptureButtonState(isReady)
    }

    private fun updateCaptureButtonState(isReady: Boolean) {
        captureButton.isEnabled = isReady
        if (isReady) {
            captureButton.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.GREEN)
        } else {
            captureButton.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.GRAY)
        }
    }

    private fun autoCaptureDocument() {
        Log.d(TAG, "AUTO-CAPTURE triggered!")
        runOnUiThread {
            overlayCard.visibility = View.VISIBLE
            overlayIcon.setImageResource(R.drawable.ic_check)
            overlayIcon.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.GREEN)
            overlayTitle.text = "Valid for capture!"
            overlaySubtitle.text = "Document captured automatically"
            
            android.widget.Toast.makeText(this, "Success! Document Captured", android.widget.Toast.LENGTH_LONG).show()
        }
        
        captureDocument()
    }

    private fun captureDocument() {
        val result = currentResult ?: return
        
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val file = java.io.File(getExternalFilesDir(null), "capture_scores.txt")
                val timestamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
                val scoreEntry = "$timestamp - Avg Score: ${result.averageScore}, Edge: ${result.edgeScore}, Bright: ${result.brightnessScore}, Glare: ${result.glareScore}, Read: ${result.readabilityScore}\n"
                file.appendText(scoreEntry)
                
                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(this@MainActivity, "Saved to: ${file.name}", android.widget.Toast.LENGTH_LONG).show()
                    showSuccessMessage()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to save score", e)
            }
        }
    }

    private fun showSuccessMessage() {
        lifecycleScope.launch {
            delay(3000)
            withContext(Dispatchers.Main) {
                overlayCard.visibility = View.GONE
                isProcessingCapture = false
            }
        }
    }

    private suspend fun <T> safeDetect(name: String, block: suspend () -> T): T? =
        runCatching { block() }
            .onFailure { Log.e(TAG, "$name detector threw: ${it.message}") }
            .getOrNull()

    private fun updateOverlay(result: FrameAnalysisResult) {
        overlayView.updateCorners(result.corners)
        val hints = mutableListOf<OverlayHint>()

        val isInFrame = result.corners?.let { pts ->
            pts.all { overlayView.guideRect.contains(it.x, it.y) }
        } ?: false

        if (result.corners != null && !isInFrame) {
            hints += OverlayHint(
                iconRes  = R.drawable.ic_crop,
                title    = "Align document",
                subtitle = "Place the document entirely inside the white frame",
                priority = 0
            )
        }

        if (isInFrame && result.edgeScore < 100) {
            hints += OverlayHint(
                iconRes  = R.drawable.ic_crop,
                title    = "4 corners not detected",
                subtitle = "Ensure all corners are visible within the frame",
                priority = 1
            )
        }

        if (result.brightnessScore < 50) {
            hints += OverlayHint(
                iconRes  = R.drawable.ic_brightness_low,
                title    = "Lighting poor",
                subtitle = "Improve lighting conditions",
                priority = 2
            )
        }

        if (result.glareScore < 50) {
            hints += OverlayHint(
                iconRes  = R.drawable.ic_glare,
                title    = "Glare detected",
                subtitle = "Move away from bright light",
                priority = 3
            )
        }

        if (result.readabilityScore < 50 && result.averageScore > 50) {
            hints += OverlayHint(
                iconRes  = R.drawable.ic_text,
                title    = "Readability poor",
                subtitle = "Hold steady and get closer",
                priority = 4
            )
        }

        if (hints.isEmpty()) {
            showAllGoodState()
        } else {
            val top = hints.minByOrNull { it.priority }!!
            showHint(top)
        }
    }

    private fun showHint(hint: OverlayHint) {
        overlayCard.visibility   = View.VISIBLE

        overlayIcon.setImageResource(hint.iconRes)
        overlayTitle.text    = hint.title
        overlaySubtitle.text = hint.subtitle

        overlayCard.animate()
            .alpha(1f)
            .setDuration(200)
            .start()
    }

    private fun showAllGoodState() {
        overlayCard.visibility   = View.GONE
    }

    private fun hasCameraPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED

    private fun requestCameraPermission() =
        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)

    private fun showPermissionDeniedMessage() {
        Log.e(TAG, "Camera permission denied")
    }

    private fun ImageProxy.toBitmap(): Bitmap? = runCatching {
        val yBuffer = planes[0].buffer
        val uBuffer = planes[1].buffer
        val vBuffer = planes[2].buffer

        val ySize = yBuffer.remaining()
        val uSize = uBuffer.remaining()
        val vSize = vBuffer.remaining()

        val nv21 = ByteArray(ySize + uSize + vSize)
        yBuffer.get(nv21, 0, ySize)
        vBuffer.get(nv21, ySize, vSize)
        uBuffer.get(nv21, ySize + vSize, uSize)

        val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
        val out = ByteArrayOutputStream()
        yuvImage.compressToJpeg(android.graphics.Rect(0, 0, width, height), 80, out)
        val bytes = out.toByteArray()
        val originalBitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

        if (imageInfo.rotationDegrees != 0) {
            val matrix = android.graphics.Matrix()
            matrix.postRotate(imageInfo.rotationDegrees.toFloat())
            Bitmap.createBitmap(originalBitmap, 0, 0, originalBitmap.width, originalBitmap.height, matrix, true)
        } else {
            originalBitmap
        }
    }.getOrNull()

    companion object {
        private const val TAG = "DocumentAnalyzer"
        
        init {
            if (!org.opencv.android.OpenCVLoader.initDebug()) {
                Log.e(TAG, "OpenCV initialization failed")
            } else {
                Log.d(TAG, "OpenCV initialization succeeded")
            }
        }
    }
}

object BlurDetection {
    fun getBlurScore(bitmap: Bitmap): Int {
        return 100
    }
}

object BrightnessCalculator {
    const val THRESHOLD_DARK   = 60f
    const val THRESHOLD_BRIGHT = 200f

    fun getBrightnessScore(bitmap: Bitmap): Int {
        return 100
    }
}

object DocumentReadability {
    fun getReadabilityScore(bitmap: Bitmap): Int {
        return 100
    }
}

object GlareDetection {
    fun getGlareScore(bitmap: Bitmap): Int {
        return 100
    }
}