package com.kameraios.app

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.kameraios.app.databinding.ActivityGalleryBinding
import com.kameraios.app.databinding.ItemMediaBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.max

/** Satu foto/video hasil kamera. Pada Live, [liveVideo] berisi klip pasangannya. */
data class Media(
    val uri: Uri,
    val isVideo: Boolean,
    val name: String,
    val dateSec: Long,
    val liveVideo: Uri? = null,
    /** true = Motion Photo: klip video tertanam di dalam file JPEG itu sendiri. */
    val embedded: Boolean = false
) {
    val isLive get() = liveVideo != null || embedded
    fun uris(): List<Uri> = listOfNotNull(uri, liveVideo)
}

/**
 * Penampil foto & video di dalam aplikasi (tanpa membuka Galeri bawaan HP).
 * Geser kiri/kanan, cubit/ketuk dua kali untuk zoom, ▶ untuk video,
 * tekan-tahan pada foto Live untuk memutar klipnya, Bagikan, dan Hapus.
 */
class GalleryActivity : AppCompatActivity() {

    private lateinit var b: ActivityGalleryBinding
    private val io = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val items = mutableListOf<Media>()
    private var adapter: MediaAdapter? = null
    private var chromeShown = true
    private var pendingDelete: Media? = null

    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
            val m = pendingDelete ?: return@registerForActivityResult
            pendingDelete = null
            if (r.resultCode != RESULT_OK) return@registerForActivityResult
            if (Build.VERSION.SDK_INT < 30) {
                // Android 10: setelah izin diberikan, hapus ulang.
                val ok = runCatching { m.uris().forEach { contentResolver.delete(it, null, null) } }
                    .isSuccess
                if (!ok) {
                    toast("Gagal menghapus")
                    return@registerForActivityResult
                }
            }
            removeItem(m)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(b.root)

        val topBase = b.gTop.paddingTop
        val bottomBase = b.gBottom.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            b.gTop.setPadding(b.gTop.paddingLeft, topBase + bars.top, b.gTop.paddingRight, b.gTop.paddingBottom)
            b.gBottom.setPadding(b.gBottom.paddingLeft, b.gBottom.paddingTop, b.gBottom.paddingRight, bottomBase + bars.bottom)
            insets
        }

        b.gBack.setOnClickListener { finish() }
        b.gShare.setOnClickListener { current()?.let { share(it) } }
        b.gDelete.setOnClickListener { current()?.let { confirmDelete(it) } }

        val startUri = intent.getStringExtra(EXTRA_URI)
        io.execute {
            val list = queryMedia()
            main.post { show(list, startUri) }
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        io.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ data

    private fun queryMedia(): List<Media> {
        data class Row(val id: Long, val name: String, val date: Long, val video: Boolean, val uri: Uri)

        val rows = mutableListOf<Row>()
        for ((base, video) in listOf(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI to false,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI to true
        )) {
            try {
                contentResolver.query(
                    base,
                    arrayOf(
                        MediaStore.MediaColumns._ID,
                        MediaStore.MediaColumns.DISPLAY_NAME,
                        MediaStore.MediaColumns.DATE_ADDED
                    ),
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                    arrayOf("%KameraIOS%"),
                    null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        rows += Row(id, c.getString(1) ?: "", c.getLong(2), video,
                            ContentUris.withAppendedId(base, id))
                    }
                }
            } catch (_: Exception) {
            }
        }

        fun baseName(n: String) = n.substringBeforeLast('.')
        // Pasangkan LIVE_xxx.jpg dengan LIVE_xxx.mp4
        val liveClips = rows.filter { it.video && it.name.startsWith("LIVE_") }
            .associateBy { baseName(it.name) }
        val pairedClips = HashSet<Long>()

        val out = mutableListOf<Media>()
        for (r in rows) {
            if (r.video) continue
            val clip = if (r.name.startsWith("LIVE_")) liveClips[baseName(r.name)] else null
            if (clip != null) pairedClips += clip.id
            // LIVE_*.jpg tanpa klip terpisah = Motion Photo (video tertanam di dalam JPEG).
            out += Media(r.uri, false, r.name, r.date, clip?.uri,
                embedded = clip == null && r.name.startsWith("LIVE_"))
        }
        for (r in rows) {
            if (r.video && r.id !in pairedClips) out += Media(r.uri, true, r.name, r.date)
        }
        // Terlama ke terbaru: foto terbaru di paling kanan, geser ke kanan = lebih lama.
        return out.sortedWith(compareBy({ it.dateSec }, { it.name }))
    }

    private fun show(list: List<Media>, startUri: String?) {
        if (list.isEmpty()) {
            toast("Belum ada foto atau video")
            finish()
            return
        }
        items.clear()
        items.addAll(list)
        val ad = MediaAdapter()
        adapter = ad
        b.pager.adapter = ad
        b.pager.offscreenPageLimit = 1
        val start = items.indexOfFirst {
            it.uri.toString() == startUri || it.liveVideo?.toString() == startUri
        }.let { if (it < 0) items.size - 1 else it }
        b.pager.setCurrentItem(start, false)
        b.pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) = updateInfo()
        })
        updateInfo()
    }

    private fun current(): Media? = items.getOrNull(b.pager.currentItem)

    private fun updateInfo() {
        val m = current() ?: return
        b.gTitle.text = SimpleDateFormat("d MMM yyyy  HH:mm", Locale("id", "ID"))
            .format(Date(m.dateSec * 1000L))
        b.gCount.text = "${b.pager.currentItem + 1} / ${items.size}"
        b.gLive.visibility = if (m.isLive) View.VISIBLE else View.INVISIBLE
        b.gHint.text = if (m.isLive) "Tahan foto untuk memutar Live" else ""
    }

    // ------------------------------------------------------------------ aksi

    private fun toggleChrome() {
        chromeShown = !chromeShown
        val a = if (chromeShown) 1f else 0f
        b.gTop.animate().alpha(a).setDuration(150).start()
        b.gBottom.animate().alpha(a).setDuration(150).start()
        b.gTop.visibility = View.VISIBLE
        b.gBottom.visibility = View.VISIBLE
        b.gBack.isClickable = chromeShown
        b.gShare.isClickable = chromeShown
        b.gDelete.isClickable = chromeShown
    }

    private fun share(m: Media) {
        try {
            val send = Intent(Intent.ACTION_SEND)
                .setType(contentResolver.getType(m.uri) ?: "*/*")
                .putExtra(Intent.EXTRA_STREAM, m.uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, "Bagikan"))
        } catch (e: Exception) {
            toast("Tidak bisa membagikan file ini")
        }
    }

    private fun confirmDelete(m: Media) {
        val what = if (m.isVideo) "video" else if (m.liveVideo != null) "foto Live" else "foto"
        AlertDialog.Builder(this)
            .setTitle("Hapus $what ini?")
            .setMessage("File akan dihapus dari HP.")
            .setNegativeButton("Batal", null)
            .setPositiveButton("Hapus") { _, _ -> delete(m) }
            .show()
    }

    private fun delete(m: Media) {
        try {
            m.uris().forEach { contentResolver.delete(it, null, null) }
            removeItem(m)
        } catch (e: SecurityException) {
            try {
                pendingDelete = m
                val sender = when {
                    Build.VERSION.SDK_INT >= 30 ->
                        MediaStore.createDeleteRequest(contentResolver, m.uris()).intentSender
                    e is RecoverableSecurityException -> e.userAction.actionIntent.intentSender
                    else -> null
                }
                if (sender == null) {
                    pendingDelete = null
                    toast("Tidak bisa menghapus file ini")
                } else {
                    deleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                }
            } catch (e2: Exception) {
                pendingDelete = null
                toast("Gagal menghapus: ${e2.message}")
            }
        } catch (e: Exception) {
            toast("Gagal menghapus: ${e.message}")
        }
    }

    private fun removeItem(m: Media) {
        val i = items.indexOf(m)
        if (i < 0) return
        items.removeAt(i)
        if (items.isEmpty()) {
            finish()
            return
        }
        adapter?.notifyItemRemoved(i)
        updateInfo()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ adapter

    private inner class MediaAdapter : RecyclerView.Adapter<MediaAdapter.VH>() {

        inner class VH(val v: ItemMediaBinding) : RecyclerView.ViewHolder(v.root) {
            var bound: Media? = null
            var pressing = false
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val vb = ItemMediaBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(vb)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, position: Int) {
            val m = items[position]
            h.bound = m
            val v = h.v
            stopVideo(h)
            v.img.setImageDrawable(null)
            v.play.visibility = if (m.isVideo) View.VISIBLE else View.GONE
            v.img.onTap = { toggleChrome() }
            v.img.onLongPressStart = null
            v.img.onLongPressEnd = null

            if (m.isVideo) {
                v.play.setOnClickListener { playVideo(h, m.uri) }
                v.video.setOnClickListener {
                    if (v.video.isPlaying) v.video.pause() else v.video.start()
                }
            } else if (m.liveVideo != null) {
                v.img.onLongPressStart = { playVideo(h, m.liveVideo, live = true) }
                v.img.onLongPressEnd = { stopVideo(h) }
            } else if (m.embedded) {
                v.img.onLongPressStart = {
                    h.pressing = true
                    playEmbedded(h, m)
                }
                v.img.onLongPressEnd = {
                    h.pressing = false
                    stopVideo(h)
                }
            }

            io.execute {
                val bmp: Bitmap? = try {
                    if (m.isVideo) contentResolver.loadThumbnail(m.uri, Size(1280, 1280), null)
                    else decode(m.uri)
                } catch (e: Exception) {
                    null
                }
                main.post {
                    if (h.bound === m) {
                        if (bmp != null) v.img.setImageBitmap(bmp)
                        else toast("Tidak bisa menampilkan file ini")
                    }
                }
            }
        }

        private fun decode(uri: Uri): Bitmap {
            val src = ImageDecoder.createSource(contentResolver, uri)
            return ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                val big = max(info.size.width, info.size.height)
                if (big > 2400) dec.setTargetSampleSize(ceil(big / 2400.0).toInt())
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }

        /** Mengeluarkan klip dari dalam JPEG Motion Photo ke cache, lalu memutarnya. */
        private fun playEmbedded(h: VH, m: Media) {
            io.execute {
                val f = java.io.File(cacheDir, "live_${m.uri.lastPathSegment}.mp4")
                val ok = (f.exists() && f.length() > 0) || MotionPhoto.extract(contentResolver, m.uri, f)
                main.post {
                    if (!h.pressing || h.bound !== m) return@post
                    if (ok) playVideo(h, Uri.fromFile(f), live = true)
                    else toast("Foto ini tidak berisi klip Live")
                }
            }
        }

        private fun playVideo(h: VH, uri: Uri, live: Boolean = false) {
            val v = h.v
            v.play.visibility = View.GONE
            v.video.visibility = View.VISIBLE
            v.video.setOnPreparedListener { mp ->
                mp.isLooping = false
                v.video.start()
                v.img.visibility = View.INVISIBLE
            }
            v.video.setOnCompletionListener {
                if (live) stopVideo(h) else {
                    // Video biasa selesai: kembali ke gambar sampul dengan tombol ▶.
                    v.video.visibility = View.GONE
                    v.img.visibility = View.VISIBLE
                    v.play.visibility = View.VISIBLE
                }
            }
            v.video.setOnErrorListener { _, _, _ ->
                stopVideo(h)
                toast("Video tidak bisa diputar")
                true
            }
            v.video.setVideoURI(uri)
        }

        private fun stopVideo(h: VH) {
            val v = h.v
            runCatching { v.video.stopPlayback() }
            v.video.visibility = View.GONE
            v.img.visibility = View.VISIBLE
            v.play.visibility = if (h.bound?.isVideo == true) View.VISIBLE else View.GONE
        }

        override fun onViewRecycled(h: VH) {
            runCatching { h.v.video.stopPlayback() }
            super.onViewRecycled(h)
        }

        override fun onViewDetachedFromWindow(h: VH) {
            stopVideo(h)
            super.onViewDetachedFromWindow(h)
        }
    }

    companion object {
        const val EXTRA_URI = "uri"
    }
}
