# Kamera iOS (Android)

Aplikasi kamera Android berbasis Kotlin, Jetpack Compose, dan CameraX. Project ini dikembangkan dari source yang diberikan, bukan dibuat ulang.

## Fitur yang tersedia di source
- Kamera foto dan video.
- Kamera depan/belakang.
- Zoom sesuai kemampuan perangkat.
- Tap-to-focus dan metering autofocus/auto exposure.
- Flash foto Off/Auto/On (bergantung dukungan flash perangkat).
- Torch untuk video (Off/On; Auto tidak menyalakan torch terus-menerus).
- Timer foto 3 dan 10 detik.
- Grid komposisi.
- Mode stabilisasi video Off/Auto/Pro. Auto memakai stabilisasi CameraX jika perangkat mendukung. Pro merekam data gyroscope untuk proses stabilisasi lanjutan di Galeri; Pro bukan stabilisasi real-time pada preview.
- Efek sinematik berbasis shader untuk video/preview. Efek ini bukan pemisahan kedalaman objek seperti sensor depth iPhone.
- Galeri dan ekspor video stabil berbasis data gyro.
- Ikon aplikasi khusus.

## Catatan kompatibilitas
Flash, stabilisasi hardware, rentang zoom, dan beberapa kemampuan kamera bergantung pada dukungan perangkat Android. Jika perangkat tidak menyediakan fitur tertentu, aplikasi tidak dapat memaksakannya.

Fitur Live Photo native dan AI super-resolution belum diimplementasikan dalam source ini. Efek blur sinematik yang tersedia bukan AI depth segmentation. Jangan menganggap hasilnya setara pemrosesan iPhone.

## Build
Buka folder project ini melalui Android Studio (JDK 17, Android Gradle Plugin 8.7.3, compile SDK 35), lalu jalankan task `assembleDebug`.
