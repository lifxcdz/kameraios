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
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.ZoomState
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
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
    private var recording: Recording? = null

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
            b.btnFlip.animate().rotationBy(180f).setDuration(300).start()
            b.previewView.animate().alpha(0.15f).setDuration(120).withEndAction {
                bindCamera()
                b.previewView.animate().alpha(1f).setDuration(220).start()
            }.start()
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

    private fun bindCamera() {
        val provider = cameraProvider ?: return

        if (!runCatching { provider.hasCamera(selectorFor(lensFacing)) }.getOrDefault(false)) {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            if (!runCatching { provider.hasCamera(selectorFor(lensFacing)) }.getOrDefault(false)) {
                toast("Kamera tidak ditemukan")
                return
            }
        }
        val selector = selectorFor(lensFacing)

        val preview = Preview.Builder().build()
            .also { it.setSurfaceProvider(b.previewView.surfaceProvider) }
        val ic = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
        val recorder = Recorder.Builder()
            .setQualitySelector(
                QualitySelector.from(
                    Quality.FHD,
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                )
            )
            .build()
        val vc = VideoCapture.withOutput(recorder)

        provider.unbindAll()
        zoomLiveData?.removeObserver(zoomObserver)

        camera = try {
            videoCapture = vc
            provider.bindToLifecycle(this, selector, preview, ic, vc)
        } catch (e: Exception) {
            // Perangkat tidak mendukung 3 use case sekaligus: jalan tanpa video/Live.
            videoCapture = null
            try {
                provider.bindToLifecycle(this, selector, preview, ic)
            } catch (e2: Exception) {
                toast("Gagal membuka kamera: ${e2.message}")
                null
            }
        }
        imageCapture = ic

        val cam = camera ?: return
        cam.cameraInfo.zoomState.value?.let { zs ->
            cam.cameraControl.setZoomRatio(1f.coerceIn(zs.minZoomRatio, zs.maxZoomRatio))
            buildZoomChips(zs)
        }
        val liveData = cam.cameraInfo.zoomState
        liveData.observe(this, zoomObserver)
        zoomLiveData = liveData

        b.btnFlash.visibility =
            if (cam.cameraInfo.hasFlashUnit()) View.VISIBLE else View.INVISIBLE
        applyFlash()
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

    private fun buildZoomChips(zs: ZoomState) {
        val min = zs.minZoomRatio
        val max = zs.maxZoomRatio
        val stops = mutableListOf<Float>()
        if (min < 0.95f) stops += (min * 10f).roundToInt() / 10f   // mis. 0.5 atau 0.6 (ultra-wide)
        stops += 1f
        if (max >= 2f) stops += 2f
        if (max >= 5f) stops += 5f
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
                    animateZoomTo(stop.coerceIn(min, max))
                }
            }
            zoomChips += chip
            b.zoomRow.addView(chip)
        }
        onZoomChanged(zs)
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
        if (zoomChips.size != zoomStops.size) return
        val r = state.zoomRatio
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
        applyFlash()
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
            Mode.VIDEO -> startRecording("VID_${stamp()}", live = false)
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
     * "Live" di sini = foto + klip video pendek (~1,5 dtk) yang direkam tepat saat shutter
     * ditekan, disimpan dengan nama yang sama (LIVE_xxx.jpg dan LIVE_xxx.mp4).
     */
    private fun captureLive() {
        if (videoCapture == null) {
            toast("Perangkat ini tidak mendukung Live, disimpan sebagai foto biasa")
            capturePhoto("IMG_${stamp()}")
            return
        }
        val name = "LIVE_${stamp()}"
        busy = true
        startRecording(name, live = true)
        capturePhoto(name)
        main.postDelayed({ recording?.stop() }, 1500)
    }

    @SuppressLint("MissingPermission")
    private fun startRecording(name: String, live: Boolean) {
        val vc = videoCapture
        if (vc == null) {
            toast("Video tidak didukung di kamera ini")
            busy = false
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
                is VideoRecordEvent.Start -> if (!live) {
                    haptic(HapticFeedbackConstants.LONG_PRESS)
                    setRecordingUi(true)
                }
                is VideoRecordEvent.Status -> if (!live) {
                    updateRecordTime(event.recordingStats.recordedDurationNanos)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    busy = false
                    setRecordingUi(false)
                    if (event.hasError()) {
                        toast("Rekaman gagal (kode ${event.error})")
                    } else if (!live) {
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
