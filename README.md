# Kamera iOS (Android, Kotlin + CameraX)

Aplikasi kamera dengan tampilan ala kamera iOS.

## Fitur

- Mode **VIDEO / FOTO / LIVE**: klik labelnya atau geser layar ke kiri/kanan
- **Zoom**: chip lensa otomatis sesuai perangkat (**0.5 / 0.6** ultra-wide, 1, 2, 5), cubit untuk zoom, animasi halus. Ultra-wide dideteksi dari panjang fokus lensa; kalau perangkat menyediakannya sebagai kamera terpisah, chip akan berpindah lensa otomatis
- **Tap-to-focus** dengan kotak fokus kuning
- **Flash** OFF / AUTO / ON (di video, ON = senter menyala terus)
- **Timer** 3 dtk / 10 dtk dengan hitung mundur dan getaran
- **Grid** 3x3
- Ganti kamera depan/belakang
- Rekam video (FHD) dengan penghitung waktu dan **stabilizer** (EIS bila didukung, kalau tidak OIS). Ada notifikasi singkat saat masuk mode VIDEO yang menyebut stabilizer apa yang aktif
- Thumbnail hasil terakhir, ketuk untuk membuka
- Haptic feedback pada shutter, ganti mode, dan timer
- Foto tersimpan di `Pictures/KameraIOS`, video di `Movies/KameraIOS`

## Live Photo (asli, bukan palsu)

Mode LIVE menghasilkan **satu file Motion Photo** (format Google/Android), bukan foto + video terpisah:

- Selama mode LIVE aktif, kamera terus merekam ke buffer berputar ~4 detik (H.264).
- Saat shutter ditekan, klip diambil **1,5 dtk sebelum** dan **1,5 dtk sesudah** jepretan.
- Klip MP4 ditempel di akhir file JPEG lengkap dengan metadata XMP, disimpan sebagai
  `LIVE_xxx.MP.jpg` di `Pictures/KameraIOS`. Google Foto dan galeri yang mendukung Motion Photo
  menampilkannya sebagai foto yang bisa diputar.

Catatan: belum ada suara di klip Live, dan galeri yang tidak mendukung Motion Photo hanya
menampilkan fotonya. Kalau buffer belum siap (baru pindah ke mode LIVE), foto disimpan biasa.

## Cara mendapatkan APK (tanpa Android Studio)

1. Buat repo baru di GitHub, upload seluruh isi folder ini (termasuk folder `.github`).
2. Buka tab **Actions** pada repo, tunggu workflow **Build APK** selesai (sekitar 3-6 menit).
3. Buka run yang selesai, unduh artifact **KameraIOS-debug-apk**, ekstrak, lalu instal `app-debug.apk`.

## Cara lain: Android Studio

Buka folder ini di Android Studio (Koala atau lebih baru), tunggu sync, lalu Run.

## Persyaratan

Android 10 (API 29) ke atas.
