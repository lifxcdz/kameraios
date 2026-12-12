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
- Thumbnail hasil terakhir, ketuk untuk membuka
- Haptic feedback pada shutter, ganti mode, dan timer
- Foto tersimpan di `Pictures/KameraIOS`, video di `Movies/KameraIOS`

## Soal "Live"

Mode LIVE menyimpan **foto + klip video ~1,5 detik** yang direkam tepat setelah shutter
ditekan, dengan nama sama (`LIVE_xxx.jpg` dan `LIVE_xxx.mp4`). Ini bukan Live Photo asli iOS:
belum ada rekaman sebelum jepretan dan belum ditautkan jadi satu file Motion Photo.

## Cara mendapatkan APK (tanpa Android Studio)

1. Buat repo baru di GitHub, upload seluruh isi folder ini (termasuk folder `.github`).
2. Buka tab **Actions** pada repo, tunggu workflow **Build APK** selesai (sekitar 3-6 menit).
3. Buka run yang selesai, unduh artifact **KameraIOS-debug-apk**, ekstrak, lalu instal `app-debug.apk`.

## Cara lain: Android Studio

Buka folder ini di Android Studio (Koala atau lebih baru), tunggu sync, lalu Run.

## Persyaratan

Android 10 (API 29) ke atas.
