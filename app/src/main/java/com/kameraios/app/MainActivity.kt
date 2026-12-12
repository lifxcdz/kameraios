package com.kameraios.app

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExtendableBuilder
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.kameraios.app.databinding.ActivityMainBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private enum class Mode { VIDEO, PHOTO, LIVE }
    private enum class Flash { OFF, AUTO, ON }

    private lateinit var b: ActivityMainBinding
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var recording: Recording? = null
    private val liveRecorder = LiveRecorder()

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var mode = Mode.PHOTO
    private var flash = Flash.OFF
    private var timerSeconds = 0

    private var counting = false
    private var countdownRunnable: Runnable? = null
    private var busy = false          // klip Live sedang direkam
    private var lastUri: Uri? = null

    private var zoomLiveData: LiveData<ZoomState>? = null
    private val zoomObserver = Observer<ZoomState> { onZoomChanged(it) }
    private var zoomStops: List<Float> = listOf(1f)
    private val zoomChips = mutableListOf<TextView>()

    // Lensa ultra-wide (0.5 / 0.6). Kalau kamera belakang "logis" sudah bisa zoom-out
    // (minZoomRatio < 1) dipakai zoom biasa; kalau ultra-wide terpisah, kita ganti lensa.
    private var ultraChecked = false
    private var ultraSelector: CameraSelector? = null
    private var ultraLabel = 0.5f
    private var useUltra = false
    private var mainMinZoom = 1f
    private var mainMaxZoom = 1f
    private var lastZoomRatio = 1f        // rasio zoom asli CameraX pada lensa aktif
    private var pendingZoom: Float? = null // dipasang setelah bind ulang

    private val yellow by lazy { ContextCompat.getColor(this, R.color.ios_yellow) }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (has(Manifest.permission.CAMERA)) {
                startCamera()
            } else {
                toast("Izin kamera diperlukan untuk memakai aplikasi ini")
            }
        }

    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                imageCapture?.targetRotation = rotation
                videoCapture?.targetRotation = rotation
                imageAnalysis?.targetRotation = rotation
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        applyInsets()
        setupButtons()
        setupGestures()
        updateModeUi()
        updateFlashUi()
        updateTimerUi()

        if (has(Manifest.permission.CAMERA)) {
            startCamera()
        } else {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            )
        }
        loadLastThumbnail()
    }

    override fun onResume() {
        super.onResume()
        orientationListener.enable()
    }

    override fun onPause() {
        orientationListener.disable()
        cancelCountdown()
        super.onPause()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        liveRecorder.shutdown()
        io.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI setup

    private fun applyInsets() {
        val topBase = b.topBar.paddingTop
        val bottomBase = b.bottomPanel.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            b.topBar.setPadding(
                b.topBar.paddingLeft, topBase + bars.top,
                b.topBar.paddingRight, b.topBar.paddingBottom
            )
            b.bottomPanel.setPadding(
                b.bottomPanel.paddingLeft, b.bottomPanel.paddingTop,
                b.bottomPanel.paddingRight, bottomBase + bars.bottom
            )
            insets
        }
    }

    private fun setupButtons() {
        b.btnFlash.setOnClickListener {
            haptic()
            flash = Flash.values()[(flash.ordinal + 1) % Flash.values().size]
            applyFlash()
        }
        b.btnTimer.setOnClickListener {
            haptic()
            timerSeconds = when (timerSeconds) { 0 -> 3; 3 -> 10; else -> 0 }
            updateTimerUi()
        }
        b.btnGrid.setOnClickListener {
            haptic()
            val on = b.gridOverlay.visibility != View.VISIBLE
            b.gridOverlay.visibility = if (on) View.VISIBLE else View.GONE
            val c = if (on) yellow else Color.WHITE
            b.btnGrid.compoundDrawableTintList = ColorStateList.valueOf(c)
        }
        b.btnFlip.setOnClickListener {
            if (recording != null || counting || busy) return@setOnClickListener
            haptic()
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            useUltra = false
            pendingZoom = 1f
            b.btnFlip.animate().rotationBy(180f).setDuration(300).start()
            rebindWithFade()
        }
        b.shutter.setOnClickListener { onShutter() }
        b.modeVideo.setOnClickListener { setMode(Mode.VIDEO) }
        b.modePhoto.setOnClickListener { setMode(Mode.PHOTO) }
        b.modeLive.setOnClickListener { setMode(Mode.LIVE) }
        b.thumb.setOnClickListener { openLast() }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGestures() {
        val scale = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val zs = camera?.cameraInfo?.zoomState?.value ?: return true
                    val target = (zs.zoomRatio * detector.scaleFactor)
                        .coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
                    camera?.cameraControl?.setZoomRatio(target)
                    return true
                }
            })
        val gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                focusAt(e.x, e.y)
                return true
            }

            override fun onFling(
                e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float
            ): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x
                val dy = e2.y - start.y
                if (abs(dx) > dp(80) && abs(dx) > abs(dy) && abs(velocityX) > 800) {
                    switchMode(if (dx < 0) 1 else -1)
                    return true
                }
                return false
            }
        })
        b.previewView.setOnTouchListener { _, ev ->
            scale.onTouchEvent(ev)
            if (!scale.isInProgress) gesture.onTouchEvent(ev)
            true
        }
    }

    // ------------------------------------------------------------------ camera

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            cameraProvider = future.get()
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun selectorFor(facing: Int) =
        CameraSelector.Builder().requireLensFacing(facing).build()

    private fun rebindWithFade() {
        b.previewView.animate().cancel()
        b.previewView.animate().alpha(0.15f).setDuration(100).withEndAction {
            bindCamera()
            b.previewView.animate().alpha(1f).setDuration(220).start()
        }.start()
    }

    /**
     * Pasang use case sesuai mode:
     *  - FOTO  : Preview + ImageCapture
     *  - LIVE  : Preview + ImageCapture + ImageAnalysis (buffer pra-jepret Live Photo)
     *  - VIDEO : Preview + VideoCapture (dengan stabilizer)
     * Dipisah per mode supaya kombinasi stream selalu didukung perangkat.
     */
    private fun bindCamera(allowStabilizer: Boolean = true) {
        val provider = cameraProvider ?: return

        if (!runCatching { provider.hasCamera(selectorFor(lensFacing)) }.getOrDefault(false)) {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            if (!runCatching { provider.hasCamera(selectorFor(lensFacing)) }.getOrDefault(false)) {
                toast("Kamera tidak ditemukan")
                return
            }
        }
        if (lensFacing != CameraSelector.LENS_FACING_BACK) useUltra = false
        detectUltraWide(provider)

        val ultra = ultraSelector
        val selector = if (useUltra && ultra != null && lensFacing == CameraSelector.LENS_FACING_BACK)
            ultra else selectorFor(lensFacing)
        val info = runCatching { selector.filter(provider.availableCameraInfos).firstOrNull() }
            .getOrNull()

        val previewBuilder = Preview.Builder()
        val cases = mutableListOf<UseCase>()
        var ic: ImageCapture? = null
        var vc: VideoCapture<Recorder>? = null
        var ia: ImageAnalysis? = null
        var stabNote: String? = null

        when (mode) {
            Mode.VIDEO -> {
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(
                            Quality.FHD,
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                        )
                    )
                    .build()
                val vcb = VideoCapture.Builder(recorder)
                if (allowStabilizer) stabNote = applyStabilizer(info, previewBuilder, vcb)
                vc = vcb.build()
                cases += vc
            }
            Mode.PHOTO, Mode.LIVE -> {
                ic = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                cases += ic
                if (mode == Mode.LIVE) {
                    // 4:3 supaya sama dengan foto; 1280x960 cukup tajam & ringan di-encode.
                    val rs = ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1280, 960),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                            )
                        )
                        .build()
                    ia = ImageAnalysis.Builder()
                        .setResolutionSelector(rs)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { a ->
                            a.setAnalyzer(liveRecorder.executor) { img ->
                                try {
                                    liveRecorder.feed(img)
                                } finally {
                                    img.close()
                                }
                            }
                        }
                    cases += ia
                }
            }
        }
        liveRecorder.stop()   // kosongkan buffer lama; encoder jalan lagi otomatis di mode LIVE

        val preview = previewBuilder.build()
            .also { it.setSurfaceProvider(b.previewView.surfaceProvider) }

        provider.unbindAll()
        zoomLiveData?.removeObserver(zoomObserver)

        videoCapture = vc
        imageCapture = ic
        imageAnalysis = ia

        camera = try {
            provider.bindToLifecycle(this, selector, preview, *cases.toTypedArray())
        } catch (e: Exception) {
            if (allowStabilizer && mode == Mode.VIDEO) {
                // Stabilizer ditolak perangkat: ulangi tanpa stabilizer.
                bindCamera(allowStabilizer = false)
                return
            }
            toast("Gagal membuka kamera: ${e.message}")
            null
        }

        val cam = camera ?: return
        cam.cameraInfo.zoomState.value?.let { zs ->
            if (!(useUltra)) {
                mainMinZoom = zs.minZoomRatio
                mainMaxZoom = zs.maxZoomRatio
            }
            val want = (pendingZoom ?: 1f).coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
            pendingZoom = null
            cam.cameraControl.setZoomRatio(want)
            lastZoomRatio = want
            buildZoomChips(zs)
        }
        val liveData = cam.cameraInfo.zoomState
        liveData.observe(this, zoomObserver)
        zoomLiveData = liveData

        b.btnFlash.visibility =
            if (cam.cameraInfo.hasFlashUnit()) View.VISIBLE else View.INVISIBLE
        applyFlash()

        if (mode == Mode.VIDEO && allowStabilizer && stabNote != null) toast(stabNote)
    }

    // ------------------------------------------------------------------ stabilizer

    /**
     * Aktifkan stabilizer terbaik yang didukung perangkat, urutan:
     * 1) stabilisasi video elektronik (EIS) di VideoCapture,
     * 2) stabilisasi optik (OIS) lewat Camera2.
     * Mengembalikan keterangan untuk toast.
     */
    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun applyStabilizer(
        info: CameraInfo?,
        previewBuilder: Preview.Builder,
        videoBuilder: VideoCapture.Builder<Recorder>
    ): String {
        if (info == null) return "Stabilizer tidak tersedia"

        val eis = runCatching { Recorder.getVideoCapabilities(info).isStabilizationSupported }
            .getOrDefault(false)
        if (eis) {
            videoBuilder.setVideoStabilizationEnabled(true)
            return "Stabilizer video aktif"
        }
        val ois = runCatching {
            Camera2CameraInfo.from(info)
                .getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        }.getOrDefault(false)
        if (ois) {
            enableOis(previewBuilder)
            enableOis(videoBuilder)
            return "Stabilizer optik aktif"
        }
        return "Perangkat ini tidak mendukung stabilizer video"
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun <T> enableOis(builder: ExtendableBuilder<T>) {
        Camera2Interop.Extender(builder).setCaptureRequestOption(
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
        )
    }

    // ------------------------------------------------------------------ ultra-wide 0.5 / 0.6

    /**
     * Cari kamera belakang yang lebih lebar dari kamera utama (ultra-wide) lewat panjang fokus
     * setara 35mm. Label zoom dihitung dari rasionya, jadi otomatis 0.5 atau 0.6 sesuai perangkat.
     */
    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun detectUltraWide(provider: ProcessCameraProvider) {
        if (ultraChecked) return
        ultraChecked = true
        try {
            val backInfos = provider.availableCameraInfos.filter {
                Camera2CameraInfo.from(it)
                    .getCameraCharacteristic(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }
            if (backInfos.size < 2) return
            val mainInfo = CameraSelector.DEFAULT_BACK_CAMERA.filter(backInfos).firstOrNull()
                ?: return
            val mainEq = equivFocal(mainInfo) ?: return

            var best: CameraInfo? = null
            var bestRatio = 1f
            for (cam in backInfos) {
                val eq = equivFocal(cam) ?: continue
                val ratio = eq / mainEq
                if (ratio in 0.4f..0.75f && ratio < bestRatio) {
                    best = cam
                    bestRatio = ratio
                }
            }
            val ultra = best ?: return
            val id = Camera2CameraInfo.from(ultra).cameraId
            ultraSelector = CameraSelector.Builder()
                .requireLensFacing(CameraSelector.LENS_FACING_BACK)
                .addCameraFilter { list ->
                    list.filter { Camera2CameraInfo.from(it).cameraId == id }
                }
                .build()
            ultraLabel = ((bestRatio * 10f).roundToInt() / 10f).coerceIn(0.4f, 0.7f)
        } catch (e: Exception) {
            ultraSelector = null
        }
    }

    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun equivFocal(info: CameraInfo): Float? {
        val c2 = Camera2CameraInfo.from(info)
        val focal = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.minOrNull() ?: return null
        val size = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            ?: return null
        val diag = hypot(size.width, size.height)
        if (diag <= 0f) return null
        return focal * 43.27f / diag
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        val point = b.previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
        showFocusRing(x, y)
    }

    private fun showFocusRing(x: Float, y: Float) {
        val ring = b.focusRing
        val half = dp(40).toFloat()
        ring.animate().cancel()
        ring.x = x - half
        ring.y = y - half
        ring.visibility = View.VISIBLE
        ring.alpha = 1f
        ring.scaleX = 1.4f
        ring.scaleY = 1.4f
        ring.animate().setStartDelay(0).scaleX(1f).scaleY(1f).setDuration(200)
            .withEndAction {
                ring.animate().setStartDelay(800).alpha(0f).setDuration(250)
                    .withEndAction { ring.visibility = View.GONE }
                    .start()
            }.start()
    }

    // ------------------------------------------------------------------ zoom

    /** Zoom yang ditampilkan ke pengguna (0.5 / 1 / 2 ...) dari rasio asli CameraX. */
    private fun displayZoom(nativeRatio: Float): Float =
        if (useUltra) nativeRatio * ultraLabel else nativeRatio

    private fun buildZoomChips(zs: ZoomState) {
        val stops = mutableListOf<Float>()
        val front = lensFacing != CameraSelector.LENS_FACING_BACK
        val logicalWide = mainMinZoom < 0.95f
        when {
            front -> Unit
            logicalWide -> stops += (mainMinZoom * 10f).roundToInt() / 10f  // 0.5 / 0.6 bawaan
            ultraSelector != null -> stops += ultraLabel                    // lensa ultra-wide terpisah
        }
        stops += 1f
        if (mainMaxZoom >= 2f) stops += 2f
        if (mainMaxZoom >= 5f) stops += 5f
        zoomStops = stops

        b.zoomRow.removeAllViews()
        zoomChips.clear()
        stops.forEach { stop ->
            val chip = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                    marginStart = dp(5)
                    marginEnd = dp(5)
                }
                gravity = Gravity.CENTER
                setBackgroundResource(R.drawable.bg_chip)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                setOnClickListener {
                    haptic()
                    onZoomChipClicked(stop)
                }
            }
            zoomChips += chip
            b.zoomRow.addView(chip)
        }
        onZoomChanged(zs)
    }

    private fun onZoomChipClicked(stop: Float) {
        if (recording != null || busy) return
        val wantUltra = stop < 0.95f && mainMinZoom >= 0.95f && ultraSelector != null
        when {
            wantUltra -> {
                if (!useUltra) {
                    useUltra = true
                    pendingZoom = 1f
                    rebindWithFade()
                } else {
                    animateZoomTo(1f)
                }
            }
            useUltra -> {
                useUltra = false
                pendingZoom = stop
                rebindWithFade()
            }
            else -> {
                val zs = camera?.cameraInfo?.zoomState?.value ?: return
                animateZoomTo(stop.coerceIn(zs.minZoomRatio, zs.maxZoomRatio))
            }
        }
    }

    private fun animateZoomTo(target: Float) {
        val cur = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: return
        ValueAnimator.ofFloat(cur, target).apply {
            duration = 220
            addUpdateListener { camera?.cameraControl?.setZoomRatio(it.animatedValue as Float) }
            start()
        }
    }

    private fun onZoomChanged(state: ZoomState) {
        lastZoomRatio = state.zoomRatio
        if (zoomChips.size != zoomStops.size) return
        val r = displayZoom(state.zoomRatio)
        val active = zoomStops.indexOfLast { it <= r + 0.05f }.coerceAtLeast(0)
        zoomChips.forEachIndexed { i, chip ->
            if (i == active) {
                chip.text = fmt(r) + "×"
                chip.setTextColor(yellow)
            } else {
                chip.text = fmt(zoomStops[i])
                chip.setTextColor(Color.WHITE)
            }
        }
    }

    private fun fmt(v: Float): String =
        if (abs(v - v.roundToInt()) < 0.05f) v.roundToInt().toString()
        else String.format(Locale.US, "%.1f", v)

    // ------------------------------------------------------------------ flash / timer / mode UI

    private fun applyFlash() {
        imageCapture?.flashMode = when (flash) {
            Flash.OFF -> ImageCapture.FLASH_MODE_OFF
            Flash.AUTO -> ImageCapture.FLASH_MODE_AUTO
            Flash.ON -> ImageCapture.FLASH_MODE_ON
        }
        // Di mode video, "ON" berarti senter (torch) menyala terus.
        camera?.cameraControl?.enableTorch(flash == Flash.ON && mode == Mode.VIDEO)
        updateFlashUi()
    }

    private fun updateFlashUi() {
        val c = if (flash == Flash.ON) yellow else Color.WHITE
        b.btnFlash.setTextColor(c)
        b.btnFlash.compoundDrawableTintList = ColorStateList.valueOf(c)
        b.btnFlash.text = if (flash == Flash.AUTO) "A" else ""
        b.btnFlash.alpha = if (flash == Flash.OFF) 0.6f else 1f
    }

    private fun updateTimerUi() {
        val c = if (timerSeconds > 0) yellow else Color.WHITE
        b.btnTimer.setTextColor(c)
        b.btnTimer.compoundDrawableTintList = ColorStateList.valueOf(c)
        b.btnTimer.text = if (timerSeconds > 0) "${timerSeconds}s" else ""
    }

    private fun switchMode(delta: Int) {
        val all = Mode.values()
        val next = (mode.ordinal + delta).coerceIn(0, all.size - 1)
        if (next != mode.ordinal) setMode(all[next])
    }

    private fun setMode(m: Mode) {
        if (m == mode || recording != null || counting || busy) return
        haptic(HapticFeedbackConstants.CLOCK_TICK)
        mode = m
        updateModeUi()
        pendingZoom = lastZoomRatio   // pertahankan zoom saat use case diganti
        rebindWithFade()
    }

    private fun updateModeUi() {
        mapOf(Mode.VIDEO to b.modeVideo, Mode.PHOTO to b.modePhoto, Mode.LIVE to b.modeLive)
            .forEach { (m, tv) ->
                tv.setTextColor(if (m == mode) yellow else 0xB3FFFFFF.toInt())
            }
        b.tvLive.visibility = if (mode == Mode.LIVE) View.VISIBLE else View.INVISIBLE
        b.shutterInner.setBackgroundResource(
            if (mode == Mode.VIDEO) R.drawable.bg_shutter_red else R.drawable.bg_shutter_white
        )
    }

    // ------------------------------------------------------------------ shutter

    private fun onShutter() {
        if (counting) {
            cancelCountdown()
            return
        }
        if (busy) return
        if (recording != null) {
            recording?.stop()
            return
        }
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
        if (timerSeconds > 0) startCountdown { performCapture() } else performCapture()
    }

    private fun performCapture() {
        when (mode) {
            Mode.PHOTO -> capturePhoto("IMG_${stamp()}")
            Mode.LIVE -> captureLive()
            Mode.VIDEO -> startRecording("VID_${stamp()}")
        }
    }

    private fun startCountdown(onDone: () -> Unit) {
        counting = true
        var left = timerSeconds
        b.countdownText.visibility = View.VISIBLE
        val tick = object : Runnable {
            override fun run() {
                if (left <= 0) {
                    b.countdownText.visibility = View.GONE
                    counting = false
                    countdownRunnable = null
                    onDone()
                    return
                }
                b.countdownText.text = left.toString()
                b.countdownText.scaleX = 1.3f
                b.countdownText.scaleY = 1.3f
                b.countdownText.animate().scaleX(1f).scaleY(1f).setDuration(300).start()
                haptic(HapticFeedbackConstants.CLOCK_TICK)
                left--
                main.postDelayed(this, 1000)
            }
        }
        countdownRunnable = tick
        main.post(tick)
    }

    private fun cancelCountdown() {
        countdownRunnable?.let { main.removeCallbacks(it) }
        countdownRunnable = null
        counting = false
        b.countdownText.visibility = View.GONE
    }

    // ------------------------------------------------------------------ foto

    private fun capturePhoto(name: String) {
        val ic = imageCapture ?: return
        flashEffect()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/KameraIOS")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()
        ic.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    output.savedUri?.let { setThumb(it) }
                }

                override fun onError(exc: ImageCaptureException) {
                    toast("Gagal menyimpan foto: ${exc.message}")
                }
            })
    }

    private fun flashEffect() {
        b.flashOverlay.apply {
            visibility = View.VISIBLE
            alpha = 0.85f
            animate().alpha(0f).setDuration(180).withEndAction { visibility = View.GONE }.start()
        }
    }

    // ------------------------------------------------------------------ video & live

    /**
     * Live Photo asli (Motion Photo): satu file JPEG berisi klip video ~3 detik, yaitu
     * ~1,5 dtk SEBELUM dan ~1,5 dtk SESUDAH shutter ditekan. Klip pra-jepret diambil dari
     * buffer berputar [LiveRecorder] yang terus merekam selama mode LIVE aktif.
     */
    private fun captureLive() {
        val ic = imageCapture
        if (ic == null || imageAnalysis == null || !liveRecorder.isReady()) {
            toast("Live belum siap, disimpan sebagai foto biasa")
            capturePhoto("IMG_${stamp()}")
            return
        }
        busy = true
        flashEffect()

        val name = "LIVE_${stamp()}"
        val tmp = File.createTempFile("live_", ".jpg", cacheDir)
        var photoDone = false
        var photoOk = false
        var clipDone = false
        var clip: LiveClip? = null

        fun finishIfReady() {
            if (!photoDone || !clipDone) return
            if (!photoOk) {
                tmp.delete()
                busy = false
                toast("Gagal menyimpan foto Live")
                return
            }
            saveLive(name, tmp, clip)
        }

        // Klip: ambil dari buffer (pra-jepret) lalu tunggu ~1,5 dtk pasca-jepret.
        liveRecorder.requestCapture { c ->
            main.post {
                clip = c
                clipDone = true
                finishIfReady()
            }
        }

        val options = ImageCapture.OutputFileOptions.Builder(tmp).build()
        ic.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    photoOk = true
                    photoDone = true
                    finishIfReady()
                }

                override fun onError(exc: ImageCaptureException) {
                    photoDone = true
                    finishIfReady()
                }
            })
    }

    /** Gabungkan foto + klip jadi Motion Photo lalu simpan ke galeri (di thread IO). */
    private fun saveLive(name: String, jpegFile: File, clip: LiveClip?) {
        io.execute {
            var uri: Uri? = null
            var isLive = false
            try {
                val jpeg = jpegFile.readBytes()
                var data = jpeg
                if (clip != null) {
                    val mp4 = File.createTempFile("live_", ".mp4", cacheDir)
                    try {
                        MotionPhotoWriter.muxClip(clip, mp4)
                        data = MotionPhotoWriter.build(jpeg, mp4.readBytes(), clip.photoPtsUs)
                        isLive = true
                    } catch (e: Exception) {
                        data = jpeg   // gagal bikin klip: simpan fotonya saja
                    } finally {
                        mp4.delete()
                    }
                }
                uri = insertJpeg(if (isLive) "$name.MP.jpg" else "$name.jpg", data)
            } catch (e: Exception) {
                uri = null
            } finally {
                jpegFile.delete()
            }
            main.post {
                busy = false
                if (uri != null) {
                    setThumb(uri)
                    if (!isLive) toast("Klip Live gagal dibuat, disimpan sebagai foto biasa")
                } else {
                    toast("Gagal menyimpan foto Live")
                }
            }
        }
    }

    private fun insertJpeg(displayName: String, data: ByteArray): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/KameraIOS")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = contentResolver.insert(base, values) ?: return null
        return try {
            contentResolver.openOutputStream(uri)?.use { it.write(data) }
                ?: throw IllegalStateException("stream null")
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            contentResolver.update(uri, done, null, null)
            uri
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRecording(name: String) {
        val vc = videoCapture
        if (vc == null) {
            toast("Video tidak didukung di kamera ini")
            return
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/KameraIOS")
        }
        val options = MediaStoreOutputOptions.Builder(
            contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        var pending = vc.output.prepareRecording(this, options)
        if (has(Manifest.permission.RECORD_AUDIO)) pending = pending.withAudioEnabled()

        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    haptic(HapticFeedbackConstants.LONG_PRESS)
                    setRecordingUi(true)
                }
                is VideoRecordEvent.Status ->
                    updateRecordTime(event.recordingStats.recordedDurationNanos)
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    setRecordingUi(false)
                    if (event.hasError()) {
                        toast("Rekaman gagal (kode ${event.error})")
                    } else {
                        setThumb(event.outputResults.outputUri)
                    }
                }
                else -> Unit
            }
        }
    }

    private fun setRecordingUi(on: Boolean) {
        b.recordTime.visibility = if (on) View.VISIBLE else View.GONE
        b.modeRow.visibility = if (on) View.INVISIBLE else View.VISIBLE
        if (on) {
            b.shutterInner.setBackgroundResource(R.drawable.bg_shutter_stop)
            b.shutterInner.animate().scaleX(0.62f).scaleY(0.62f).setDuration(150).start()
        } else {
            b.recordTime.text = "00:00"
            b.shutterInner.animate().scaleX(1f).scaleY(1f).setDuration(150).start()
            updateModeUi()
        }
    }

    private fun updateRecordTime(nanos: Long) {
        val s = nanos / 1_000_000_000L
        b.recordTime.text = String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }

    // ------------------------------------------------------------------ thumbnail & galeri

    private fun setThumb(uri: Uri) {
        lastUri = uri
        io.execute {
            val bmp = try {
                contentResolver.loadThumbnail(uri, Size(256, 256), null)
            } catch (e: Exception) {
                null
            }
            if (bmp != null) main.post { b.thumb.setImageBitmap(bmp) }
        }
    }

    private fun loadLastThumbnail() {
        io.execute {
            val newest = listOf(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            ).mapNotNull { base ->
                try {
                    contentResolver.query(
                        base,
                        arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED),
                        "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                        arrayOf("%KameraIOS%"),
                        "${MediaStore.MediaColumns.DATE_ADDED} DESC"
                    )?.use { c ->
                        if (c.moveToFirst())
                            Pair(ContentUris.withAppendedId(base, c.getLong(0)), c.getLong(1))
                        else null
                    }
                } catch (e: Exception) {
                    null
                }
            }.maxByOrNull { it.second }
            newest?.let { main.post { setThumb(it.first) } }
        }
    }

    private fun openLast() {
        val uri = lastUri
        if (uri == null) {
            toast("Belum ada foto atau video")
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, contentResolver.getType(uri))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: Exception) {
            toast("Tidak ada aplikasi galeri untuk membuka file ini")
        }
    }

    // ------------------------------------------------------------------ util

    private fun has(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun stamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun haptic(type: Int = HapticFeedbackConstants.CONTEXT_CLICK) {
        b.root.performHapticFeedback(type)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
