# Kamera iOS (Android, Kotlin + CameraX)

Aplikasi kamera dengan tampilan ala kamera iOS.

## Fitur

- Mode **VIDEO / FOTO / LIVE**: klik labelnya atau geser layar ke kiri/kanan
- **Zoom**: chip lensa (otomatis menyesuaikan perangkat, mis. 0.6 / 1 / 2 / 5), cubit untuk zoom, animasi halus
- **Tap-to-focus** dengan kotak fokus kuning
- **Flash** OFF / AUTO / ON (di video, ON = senter menyala terus)
- **Timer** 3 dtk / 10 dtk dengan hitung mundur dan getaran
- **Grid** 3x3
- Ganti kamera depan/belakang
- Rekam video (FHD) dengan penghitung waktu
- Thumbnail hasil terakhir: ketuk untuk membuka **penampil di dalam app** (bukan Galeri HP): geser antar foto/video, cubit atau ketuk dua kali untuk zoom, ▶ untuk memutar video, tekan-tahan foto Live untuk memutar klipnya, Bagikan, Hapus
- **Stabilizer video**: tombol STAB di mode VIDEO (menyalakan stabilisasi video/optik bawaan HP lewat Camera2)
- **Zoom 0.5 / 0.6**: otomatis dari kamera logis HP (Android 11+) atau dari lensa ultra-wide terpisah; tekan-tahan chip zoom untuk melihat info lensa yang terdeteksi
- Haptic feedback pada shutter, ganti mode, dan timer
- Foto tersimpan di `Pictures/KameraIOS`, video di `Movies/KameraIOS`

## Soal "Live"

Mode LIVE menyimpan **satu file `LIVE_xxx.jpg` berformat Motion Photo (Google)**: foto + klip video
~1,5 detik yang direkam tepat setelah shutter ditekan, ditanam di dalam JPEG dengan metadata XMP.
Google Foto dan galeri lain yang mendukung format Motion Photo mengenalinya sebagai foto Live/Motion;
galeri yang tidak mendukungnya menampilkannya sebagai foto biasa. Ini bukan Live Photo asli iOS
(.HEIC + .MOV), dan belum ada rekaman *sebelum* jepretan.

## Cara mendapatkan APK (tanpa Android Studio)

1. Buat repo baru di GitHub, upload seluruh isi folder ini (termasuk folder `.github`).
2. Buka tab **Actions** pada repo, tunggu workflow **Build APK** selesai (sekitar 3-6 menit).
3. Buka run yang selesai, unduh artifact **KameraIOS-debug-apk**, ekstrak, lalu instal `app-debug.apk`.

## Cara lain: Android Studio

Buka folder ini di Android Studio (Koala atau lebih baru), tunggu sync, lalu Run.

## Catatan

- Tombol zoom 0.5/0.6 hanya muncul kalau HP punya lensa ultra-wide yang bisa dibuka aplikasi pihak ketiga. Beberapa HP menyembunyikan lensa itu dari aplikasi biasa.
- Tombol STAB redup kalau HP tidak menyediakan stabilizer untuk kamera yang sedang dipakai. Stabilizer software buatan sendiri belum ada.

## Persyaratan

Android 10 (API 29) ke atas.
