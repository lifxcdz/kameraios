package com.kameraios.app

import android.media.MediaCodec
import android.media.MediaMuxer
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * Membuat satu file Motion Photo asli (format Google / Android): JPEG berisi metadata XMP
 * lalu klip MP4 ditempel di akhir file. Google Foto & galeri yang mendukung Motion Photo
 * akan menampilkannya sebagai foto yang bisa diputar (seperti Live Photo).
 */
object MotionPhotoWriter {

    /** Mux klip H.264 ke file MP4. */
    fun muxClip(clip: LiveClip, out: File) {
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            muxer.setOrientationHint(clip.rotationDegrees)
            val track = muxer.addTrack(clip.format)
            muxer.start()
            val base = clip.samples.first().ptsUs
            val info = MediaCodec.BufferInfo()
            for (s in clip.samples) {
                info.set(0, s.data.size, s.ptsUs - base, s.flags)
                muxer.writeSampleData(track, ByteBuffer.wrap(s.data), info)
            }
            muxer.stop()
        } finally {
            muxer.release()
        }
    }

    /** Gabungkan JPEG + MP4 menjadi satu Motion Photo. */
    fun build(jpeg: ByteArray, mp4: ByteArray, photoPtsUs: Long): ByteArray {
        require(jpeg.size > 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) {
            "Bukan file JPEG"
        }
        val xmp = buildXmp(mp4.size, photoPtsUs)
        val out = ByteArrayOutputStream(jpeg.size + mp4.size + xmp.size + 64)
        out.write(0xFF); out.write(0xD8)

        var pos = 2
        var inserted = false
        while (pos + 4 <= jpeg.size && (jpeg[pos].toInt() and 0xFF) == 0xFF) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker == 0xDA || marker == 0xD9) break // SOS / EOI: data gambar dimulai
            val len = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            val end = pos + 2 + len
            if (end > jpeg.size) break

            // Buang XMP lama (kalau ada), pertahankan Exif & segmen lain.
            if (marker == 0xE1 && isXmp(jpeg, pos + 4)) {
                pos = end
                continue
            }
            // XMP disisipkan setelah APP0/APP1(Exif), sebelum segmen lain.
            if (!inserted && marker != 0xE0 && marker != 0xE1) {
                out.write(xmp)
                inserted = true
            }
            out.write(jpeg, pos, end - pos)
            pos = end
        }
        if (!inserted) out.write(xmp)
        out.write(jpeg, pos, jpeg.size - pos)
        out.write(mp4)
        return out.toByteArray()
    }

    private val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)

    private fun isXmp(b: ByteArray, off: Int): Boolean {
        if (off + XMP_HEADER.size > b.size) return false
        for (i in XMP_HEADER.indices) if (b[off + i] != XMP_HEADER[i]) return false
        return true
    }

    private fun buildXmp(videoSize: Int, photoPtsUs: Long): ByteArray {
        val xml = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="Adobe XMP Core 5.1.0-jc003">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
    xmlns:Container="http://ns.google.com/photos/1.0/container/"
    xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
    GCamera:MotionPhoto="1"
    GCamera:MotionPhotoVersion="1"
    GCamera:MotionPhotoPresentationTimestampUs="$photoPtsUs"
    GCamera:MicroVideo="1"
    GCamera:MicroVideoVersion="1"
    GCamera:MicroVideoOffset="$videoSize"
    GCamera:MicroVideoPresentationTimestampUs="$photoPtsUs">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$videoSize" Item:Padding="0"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""
        val payload = xml.toByteArray(Charsets.UTF_8)
        val body = XMP_HEADER + payload
        val len = body.size + 2
        require(len <= 0xFFFF) { "XMP terlalu besar" }
        val seg = ByteArrayOutputStream(len + 2)
        seg.write(0xFF); seg.write(0xE1)
        seg.write((len shr 8) and 0xFF); seg.write(len and 0xFF)
        seg.write(body)
        return seg.toByteArray()
    }
}
