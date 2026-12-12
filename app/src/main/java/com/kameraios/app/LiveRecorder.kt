package com.kameraios.app

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/** Satu sampel video H.264 hasil encode. */
class LiveSample(val data: ByteArray, val ptsUs: Long, val flags: Int)

/** Klip siap mux: sampel sebelum + sesudah jepretan. */
class LiveClip(
    val format: MediaFormat,
    val samples: List<LiveSample>,
    val rotationDegrees: Int,
    /** Posisi (mikrodetik) dalam klip yang cocok dengan momen foto. */
    val photoPtsUs: Long
)

/**
 * Perekam buffer berputar untuk Live Photo asli.
 *
 * Selama mode LIVE aktif, frame kamera terus di-encode ke H.264 dan disimpan di buffer
 * ~4 detik. Saat shutter ditekan, klip diambil dari buffer SEBELUM jepretan (pra-rekam)
 * ditambah beberapa saat SESUDAH jepretan, persis seperti Live Photo iOS / Motion Photo.
 *
 * Semua pekerjaan encode berjalan di [executor] (satu thread), jadi tidak perlu lock.
 */
class LiveRecorder {

    /** Executor untuk ImageAnalysis.setAnalyzer(). */
    val executor = Executors.newSingleThreadExecutor()

    private var codec: MediaCodec? = null
    private var outFormat: MediaFormat? = null
    private var width = 0
    private var height = 0

    private val samples = ArrayDeque<LiveSample>()
    private var lastInPtsUs = 0L
    private var lastOutPtsUs = 0L
    private var lastRotation = 0

    private class Pending(
        val t0: Long,
        val rotation: Int,
        val createdMs: Long,
        val cb: (LiveClip?) -> Unit
    )

    private var pending: Pending? = null

    // ------------------------------------------------------------------ analyzer

    /** Dipanggil dari analyzer ImageAnalysis (di [executor]). Tidak menutup [img]. */
    fun feed(img: ImageProxy) {
        try {
            if (codec != null && (img.width != width || img.height != height)) releaseCodec()
            if (codec == null && !startCodec(img.width, img.height)) return
            val c = codec ?: return

            val ptsUs = img.imageInfo.timestamp / 1000L
            lastInPtsUs = ptsUs
            lastRotation = img.imageInfo.rotationDegrees

            val idx = c.dequeueInputBuffer(0)
            if (idx >= 0) {
                val dst = c.getInputImage(idx)
                if (dst != null) {
                    copyYuv(img, dst)
                    c.queueInputBuffer(idx, 0, width * height * 3 / 2, ptsUs, 0)
                } else {
                    c.queueInputBuffer(idx, 0, 0, ptsUs, 0)
                }
            }
            drain()
            checkPending()
        } catch (e: Exception) {
            // Encoder bermasalah: matikan buffer, mode Live akan jatuh ke foto biasa.
            releaseCodec()
            failPending()
        }
    }

    /** True kalau buffer sudah berisi cukup data untuk membuat klip. */
    fun isReady(): Boolean = executorSafeReady

    @Volatile
    private var executorSafeReady = false

    // ------------------------------------------------------------------ capture

    /**
     * Minta klip untuk jepretan yang terjadi SEKARANG. [cb] dipanggil di thread [executor]
     * dengan klip, atau null kalau gagal.
     */
    fun requestCapture(cb: (LiveClip?) -> Unit) {
        executor.execute {
            if (codec == null || lastInPtsUs == 0L || samples.isEmpty()) {
                cb(null)
                return@execute
            }
            failPending()
            pending = Pending(lastInPtsUs, lastRotation, System.currentTimeMillis(), cb)
        }
    }

    private fun checkPending() {
        val p = pending ?: return
        if (lastOutPtsUs >= p.t0 + POST_US) {
            pending = null
            p.cb(buildClip(p))
        } else if (System.currentTimeMillis() - p.createdMs > TIMEOUT_MS) {
            pending = null
            p.cb(null)
        }
    }

    private fun failPending() {
        val p = pending ?: return
        pending = null
        p.cb(null)
    }

    private fun buildClip(p: Pending): LiveClip? {
        val format = outFormat ?: return null
        val list = samples.toList()
        if (list.isEmpty()) return null

        // Mulai dari keyframe terakhir yang berada di/ sebelum (t0 - PRE).
        val target = p.t0 - PRE_US
        var start = -1
        for (i in list.indices) {
            val isKey = (list[i].flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
            if (isKey && list[i].ptsUs <= target) start = i
        }
        if (start < 0) {
            // Buffer belum cukup panjang: pakai keyframe paling awal yang ada.
            start = list.indexOfFirst { (it.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 }
        }
        if (start < 0) return null

        val endLimit = p.t0 + POST_US
        val clip = ArrayList<LiveSample>()
        for (i in start until list.size) {
            if (list[i].ptsUs > endLimit) break
            clip += list[i]
        }
        if (clip.size < 2) return null
        val photoPts = (p.t0 - clip.first().ptsUs).coerceAtLeast(0L)
        return LiveClip(format, clip, p.rotation, photoPts)
    }

    // ------------------------------------------------------------------ encoder

    private fun startCodec(w: Int, h: Int): Boolean {
        return try {
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
                )
                setInteger(MediaFormat.KEY_BIT_RATE, 10_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c.start()
            codec = c
            width = w
            height = h
            samples.clear()
            outFormat = null
            true
        } catch (e: Exception) {
            codec = null
            false
        }
    }

    private fun drain() {
        val c = codec ?: return
        val info = MediaCodec.BufferInfo()
        while (true) {
            val i = c.dequeueOutputBuffer(info, 0)
            when {
                i == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outFormat = c.outputFormat
                i >= 0 -> {
                    val buf = c.getOutputBuffer(i)
                    val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (buf != null && info.size > 0 && !isConfig) {
                        val bytes = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.get(bytes)
                        samples.addLast(LiveSample(bytes, info.presentationTimeUs, info.flags))
                        lastOutPtsUs = info.presentationTimeUs
                        // Simpan hanya ~4 detik terakhir.
                        while (samples.size > 1 &&
                            samples.first().ptsUs < lastOutPtsUs - KEEP_US
                        ) samples.removeFirst()
                        if (outFormat != null && samples.size >= 8) executorSafeReady = true
                    }
                    c.releaseOutputBuffer(i, false)
                }
            }
        }
    }

    /** Hentikan encoder dan kosongkan buffer (dipanggil saat mode Live ditinggalkan). */
    fun stop() {
        executor.execute {
            failPending()
            releaseCodec()
        }
    }

    fun shutdown() {
        executor.execute {
            failPending()
            releaseCodec()
        }
        executor.shutdown()
    }

    private fun releaseCodec() {
        executorSafeReady = false
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
        outFormat = null
        samples.clear()
        lastInPtsUs = 0L
        lastOutPtsUs = 0L
    }

    // ------------------------------------------------------------------ YUV copy

    private fun copyYuv(src: ImageProxy, dst: Image) {
        val sp = src.planes
        val dp = dst.planes
        copyPlane(sp[0], dp[0], width, height)
        copyPlane(sp[1], dp[1], width / 2, height / 2)
        copyPlane(sp[2], dp[2], width / 2, height / 2)
    }

    private fun copyPlane(src: ImageProxy.PlaneProxy, dst: Image.Plane, w: Int, h: Int) {
        val s: ByteBuffer = src.buffer.duplicate()
        val d: ByteBuffer = dst.buffer.duplicate()
        val sRow = src.rowStride
        val sPix = src.pixelStride
        val dRow = dst.rowStride
        val dPix = dst.pixelStride

        if (sPix == 1 && dPix == 1) {
            for (r in 0 until h) {
                s.clear(); s.position(r * sRow); s.limit(r * sRow + w)
                d.clear(); d.position(r * dRow); d.limit(r * dRow + w)
                d.put(s)
            }
        } else {
            // Salin per-sampel supaya urutan U/V (NV12 vs NV21) tidak tertukar.
            for (r in 0 until h) {
                val so = r * sRow
                val d0 = r * dRow
                for (x in 0 until w) {
                    d.put(d0 + x * dPix, s.get(so + x * sPix))
                }
            }
        }
    }

    companion object {
        /** Durasi sebelum jepretan (Live Photo iOS ~1,5 dtk). */
        const val PRE_US = 1_500_000L

        /** Durasi sesudah jepretan. */
        const val POST_US = 1_500_000L

        private const val KEEP_US = 4_000_000L
        private const val TIMEOUT_MS = 6_000L
    }
}
