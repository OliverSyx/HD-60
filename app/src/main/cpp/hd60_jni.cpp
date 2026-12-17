// Jembatan JNI: Bitmap <-> ncnn (RIFE untuk interpolasi, Real-ESRGAN untuk upscale)
#include <jni.h>
#include <android/bitmap.h>
#include <android/log.h>

#include <mutex>
#include <string>
#include <vector>

#include "gpu.h"
#include "mat.h"
#include "rife.h"
#include "realesrgan.h"

#define TAG "hd60"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

namespace {

std::mutex g_mutex;
bool g_gpu_ready = false;
RIFE* g_rife = nullptr;
RealESRGAN* g_esr = nullptr;
int g_esr_scale = 2;

std::string toStd(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

// Bitmap ARGB_8888 (urutan byte RGBA) -> RGB rapat
bool bitmapToRgb(JNIEnv* env, jobject bmp, int& w, int& h, std::vector<unsigned char>& rgb) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        LOGE("format bitmap harus ARGB_8888");
        return false;
    }
    void* px = nullptr;
    if (AndroidBitmap_lockPixels(env, bmp, &px) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
    w = (int)info.width;
    h = (int)info.height;
    rgb.resize((size_t)w * h * 3);
    for (int y = 0; y < h; y++) {
        const unsigned char* src = (const unsigned char*)px + (size_t)y * info.stride;
        unsigned char* dst = rgb.data() + (size_t)y * w * 3;
        for (int x = 0; x < w; x++) {
            dst[0] = src[0];
            dst[1] = src[1];
            dst[2] = src[2];
            src += 4;
            dst += 3;
        }
    }
    AndroidBitmap_unlockPixels(env, bmp);
    return true;
}

// RGB rapat -> Bitmap ARGB_8888 (ukuran harus sama)
bool rgbToBitmap(JNIEnv* env, jobject bmp, int w, int h, const unsigned char* rgb) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bmp, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || (int)info.width != w || (int)info.height != h) {
        LOGE("bitmap keluaran tidak cocok: %ux%u vs %dx%d", info.width, info.height, w, h);
        return false;
    }
    void* px = nullptr;
    if (AndroidBitmap_lockPixels(env, bmp, &px) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
    for (int y = 0; y < h; y++) {
        unsigned char* dst = (unsigned char*)px + (size_t)y * info.stride;
        const unsigned char* src = rgb + (size_t)y * w * 3;
        for (int x = 0; x < w; x++) {
            dst[0] = src[0];
            dst[1] = src[1];
            dst[2] = src[2];
            dst[3] = 255;
            src += 3;
            dst += 4;
        }
    }
    AndroidBitmap_unlockPixels(env, bmp);
    return true;
}

void releaseAll() {
    delete g_rife;
    g_rife = nullptr;
    delete g_esr;
    g_esr = nullptr;
    if (g_gpu_ready) {
        ncnn::destroy_gpu_instance();
        g_gpu_ready = false;
    }
}

} // namespace

extern "C" {

// Kembalian: 0 = sukses, -1 = Vulkan tidak tersedia, -2 = gagal memuat model
JNIEXPORT jint JNICALL
Java_com_example_hd60_Native_nativeInit(JNIEnv* env, jobject, jstring rifeDir, jstring esrParam,
                                        jstring esrBin, jint esrScale) {
    std::lock_guard<std::mutex> lock(g_mutex);
    releaseAll();

    ncnn::create_gpu_instance();
    g_gpu_ready = true;
    if (ncnn::get_gpu_count() == 0) {
        LOGE("tidak ada perangkat Vulkan");
        releaseAll();
        return -1;
    }
    const int gpuid = ncnn::get_default_gpu_index();
    LOGI("memakai GPU #%d", gpuid);

    // RIFE v4: 1 thread CPU cukup, semua kerja di GPU
    g_rife = new RIFE(gpuid, false, false, false, 1, false, true);
    if (g_rife->load(toStd(env, rifeDir)) != 0) {
        releaseAll();
        return -2;
    }

    std::string param = toStd(env, esrParam);
    std::string bin = toStd(env, esrBin);
    if (!param.empty() && !bin.empty()) {
        g_esr = new RealESRGAN(gpuid, false);
        if (g_esr->load(param, bin) != 0) {
            releaseAll();
            return -2;
        }
        g_esr->scale = esrScale;
        g_esr->prepadding = 10;
        g_esr_scale = esrScale;

        const uint32_t heap = ncnn::get_gpu_device(gpuid)->get_heap_budget();
        if (heap > 1900) g_esr->tilesize = 200;
        else if (heap > 550) g_esr->tilesize = 100;
        else if (heap > 190) g_esr->tilesize = 64;
        else g_esr->tilesize = 32;
        LOGI("heap GPU %u MB, tilesize %d", heap, g_esr->tilesize);
    }
    return 0;
}

JNIEXPORT void JNICALL
Java_com_example_hd60_Native_nativeRelease(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    releaseAll();
}

// Frame tengah antara a dan b pada posisi t (0..1). Ukuran a, b, out harus sama.
JNIEXPORT jboolean JNICALL
Java_com_example_hd60_Native_nativeInterpolate(JNIEnv* env, jobject, jobject a, jobject b,
                                               jfloat t, jobject out) {
    if (!g_rife) return JNI_FALSE;
    int w0, h0, w1, h1;
    std::vector<unsigned char> rgb0, rgb1;
    if (!bitmapToRgb(env, a, w0, h0, rgb0) || !bitmapToRgb(env, b, w1, h1, rgb1)) return JNI_FALSE;
    if (w0 != w1 || h0 != h1) return JNI_FALSE;

    ncnn::Mat in0(w0, h0, (void*)rgb0.data(), (size_t)3, 3);
    ncnn::Mat in1(w0, h0, (void*)rgb1.data(), (size_t)3, 3);
    ncnn::Mat res(w0, h0, (size_t)3, 3);
    if (g_rife->process(in0, in1, t, res) != 0) return JNI_FALSE;
    return rgbToBitmap(env, out, w0, h0, (const unsigned char*)res.data) ? JNI_TRUE : JNI_FALSE;
}

// Upscale xN. Bitmap keluaran harus berukuran (w*N, h*N).
JNIEXPORT jboolean JNICALL
Java_com_example_hd60_Native_nativeUpscale(JNIEnv* env, jobject, jobject in, jobject out) {
    if (!g_esr) return JNI_FALSE;
    int w, h;
    std::vector<unsigned char> rgb;
    if (!bitmapToRgb(env, in, w, h, rgb)) return JNI_FALSE;

    ncnn::Mat src(w, h, (void*)rgb.data(), (size_t)3, 3);
    ncnn::Mat dst(w * g_esr_scale, h * g_esr_scale, (size_t)3, 3);
    if (g_esr->process(src, dst) != 0) return JNI_FALSE;
    return rgbToBitmap(env, out, w * g_esr_scale, h * g_esr_scale, (const unsigned char*)dst.data)
               ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
