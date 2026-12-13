PERBAIKAN KOMPILASI KOTLIN – KameraIOS

Salin dua file dalam ZIP ini ke path yang sama di repository, lalu commit.

1) app/src/main/java/com/kameraios/app/ZoomImageView.kt
   - Menggunakan android.widget.ImageView (sudah tersedia di Android SDK)
     alih-alih AppCompatImageView yang tidak ditambahkan sebagai dependency.

2) app/src/main/java/com/kameraios/camera/CameraController.kt
   - CameraInfo.exposureState diperlakukan sebagai ExposureState langsung,
     bukan LiveData; akses .value dihapus pada dua lokasi.

Sesudah commit, jalankan ulang GitHub Actions Build APK.
