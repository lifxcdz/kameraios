package com.kameraios.app

import android.content.ContentResolver
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Motion Photo (format Google): satu file .jpg yang berisi foto + klip video mp4 di ujung file,
 * ditambah metadata XMP supaya Google Foto (dan aplikasi galeri yang mendukung format ini)
 * mengenalinya sebagai foto "Live" / "Motion".
 */
object MotionPhoto {

    private val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)

    /** Menggabungkan [clip] ke dalam JPEG di [photo] (ditimpa di tempat). */
    fun merge(cr: ContentResolver, photo: Uri, clip: File, presentationUs: Long = 0L): Boolean {
        return try {
            val jpg = cr.openInputStream(photo)?.use { it.readBytes() } ?: return false
            val mp4 = clip.readBytes()
            val out = build(jpg, mp4, presentationUs) ?: return false
            val output = cr.openOutputStream(photo, "wt") ?: return false
            output.use { it.write(out) }
            true
        } catch (e: Exception) {
            false
        }
    }

    fun build(jpg: ByteArray, mp4: ByteArray, presentationUs: Long): ByteArray? {
        if (jpg.size < 4 || jpg[0] != 0xFF.toByte() || jpg[1] != 0xD8.toByte() || mp4.isEmpty()) return null
        val xml = xmp(mp4.size, presentationUs).toByteArray(Charsets.UTF_8)
        val segLen = 2 + XMP_HEADER.size + xml.size
        if (segLen > 0xFFFF) return null

        // Sisipkan setelah segmen APP0..APP15 di awal (Exif harus tetap tepat setelah SOI).
        var pos = 2
        while (pos + 4 <= jpg.size && jpg[pos] == 0xFF.toByte()) {
            val marker = jpg[pos + 1].toInt() and 0xFF
            if (marker < 0xE0 || marker > 0xEF) break
            val len = ((jpg[pos + 2].toInt() and 0xFF) shl 8) or (jpg[pos + 3].toInt() and 0xFF)
            pos += 2 + len
        }
        if (pos > jpg.size) return null

        val out = ByteArrayOutputStream(jpg.size + segLen + 2 + mp4.size)
        out.write(jpg, 0, pos)
        out.write(0xFF); out.write(0xE1)
        out.write(segLen shr 8); out.write(segLen and 0xFF)
        out.write(XMP_HEADER)
        out.write(xml)
        out.write(jpg, pos, jpg.size - pos)
        out.write(mp4)
        return out.toByteArray()
    }

    private fun xmp(videoLen: Int, presentationUs: Long): String = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="KameraIOS">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about=""
    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/"
    xmlns:Container="http://ns.google.com/photos/1.0/container/"
    xmlns:Item="http://ns.google.com/photos/1.0/container/item/"
    GCamera:MotionPhoto="1"
    GCamera:MotionPhotoVersion="1"
    GCamera:MotionPhotoPresentationTimestampUs="$presentationUs"
    GCamera:MicroVideo="1"
    GCamera:MicroVideoVersion="1"
    GCamera:MicroVideoOffset="$videoLen"
    GCamera:MicroVideoPresentationTimestampUs="$presentationUs">
   <Container:Directory>
    <rdf:Seq>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/>
     </rdf:li>
     <rdf:li rdf:parseType="Resource">
      <Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$videoLen" Item:Padding="0"/>
     </rdf:li>
    </rdf:Seq>
   </Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""

    /**
     * Mengambil klip mp4 dari Motion Photo ke [dest]. Mengembalikan false kalau foto ini
     * tidak berisi video tertanam.
     */
    fun extract(cr: ContentResolver, photo: Uri, dest: File): Boolean {
        return try {
            val data = cr.openInputStream(photo)?.use { it.readBytes() } ?: return false
            val head = String(data, 0, minOf(data.size, 65536), Charsets.ISO_8859_1)
            val len = Regex("""MicroVideoOffset="(\d+)"""").find(head)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""Item:Mime="video/mp4"[^>]*Item:Length="(\d+)"""").find(head)
                    ?.groupValues?.get(1)?.toIntOrNull()
            if (len == null || len <= 0 || len >= data.size) false
            else {
                dest.writeBytes(data.copyOfRange(data.size - len, data.size))
                true
            }
        } catch (e: Exception) {
            false
        }
    }
}
