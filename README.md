# HD60 Video (Android)

Aplikasi Android untuk menaikkan video ke **60 fps** (interpolasi RIFE) dan, opsional,
memperjelas ke **HD 1080p** (Real-ESRGAN `realesr-animevideov3`). Semua proses berjalan
di GPU perangkat lewat ncnn + Vulkan. Hasil: HEVC (fallback H.264) + audio asli, disimpan
di `Movies/HD60`.

## Build lewat GitHub Actions
1. Buat repo baru di GitHub, unggah seluruh isi folder ini (termasuk folder `.github`).
2. Buka tab **Actions** > **Android Build** > **Run workflow** (atau push ke `main`).
3. Setelah hijau, unduh APK di bagian **Artifacts** pada halaman run.

Workflow otomatis mengunduh ncnn, sumber RIFE/Real-ESRGAN, dan model (lihat
`scripts/fetch_deps.sh`). Build pertama ±10-20 menit, berikutnya lebih cepat karena cache.

APK rilis bertanda tangan (opsional): tambahkan secret `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, `KEY_PASSWORD`. Tanpa itu, hanya APK debug yang dibuat (sudah dioptimasi dan bisa dipasang).

## Build lokal
```
sudo apt install glslang-tools
bash scripts/fetch_deps.sh
./gradlew assembleDebug
```

## Struktur
- `app/src/main/cpp/hd60_jni.cpp` jembatan JNI Bitmap <-> ncnn
- `app/src/main/cpp/CMakeLists.txt` build RIFE + Real-ESRGAN + shader
- `VideoPipeline.kt` decode -> upscale -> interpolasi -> encode -> mux audio
- `Mp4Encoder.kt` encoder HEVC/H.264 dengan timestamp manual
- `ProcessWorker.kt` WorkManager + foreground service + simpan ke MediaStore

## Batasan versi awal
- Decode memakai `MediaMetadataRetriever.getFrameAtIndex` (Android 9+): sederhana tapi tidak secepat decoder streaming.
- Upscale 1080p di HP sangat berat; mulai dari klip pendek. Tanpa upscale, hanya interpolasi (jauh lebih ringan).
- Video HDR / bit depth 10 diproses sebagai SDR 8-bit.
- Perangkat harus mendukung Vulkan (hampir semua HP Android 9+ dengan GPU modern).

## Lisensi pihak ketiga
ncnn (BSD-3), rife-ncnn-vulkan dan Real-ESRGAN-ncnn-vulkan (MIT). Model RIFE dan Real-ESRGAN
mengikuti lisensi masing-masing proyek; periksa sebelum dipakai komersial.
