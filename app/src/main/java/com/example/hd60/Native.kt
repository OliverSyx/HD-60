package com.example.hd60

import android.graphics.Bitmap

/** Jembatan ke libhd60.so (RIFE + Real-ESRGAN lewat ncnn/Vulkan). */
object Native {
    init {
        System.loadLibrary("hd60")
    }

    const val OK = 0
    const val ERR_NO_VULKAN = -1
    const val ERR_LOAD_MODEL = -2

    /** @return 0 sukses, -1 tidak ada Vulkan, -2 gagal memuat model. esrParam kosong = tanpa upscale. */
    external fun nativeInit(rifeDir: String, esrParam: String, esrBin: String, esrScale: Int): Int
    external fun nativeRelease()

    /** Semua Bitmap harus ARGB_8888 dan ukuran a == b == out. */
    external fun nativeInterpolate(a: Bitmap, b: Bitmap, t: Float, out: Bitmap): Boolean

    /** Ukuran out harus (w*scale, h*scale). */
    external fun nativeUpscale(input: Bitmap, out: Bitmap): Boolean
}
