package com.example.hd60

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Alur: decode frame -> (opsional) upscale Real-ESRGAN -> interpolasi RIFE ke 60 fps
 *       -> encode HEVC -> gabung audio asli -> MP4.
 *
 * Upscale dilakukan SEBELUM interpolasi: upscale jauh lebih berat daripada RIFE,
 * jadi cukup N frame asli yang di-upscale, bukan 2N frame.
 */
class VideoPipeline(
    private val ctx: Context,
    private val cb: Callback,
) {
    interface Callback {
        fun onProgress(percent: Int, message: String)
        fun isCancelled(): Boolean
    }

    data class Options(
        val upscale: Boolean,
        val targetFps: Int = 60,
        val maxShortSide: Int = 1080,
        val bitrate: Int = 8_000_000,
    )

    private fun checkCancel() {
        if (cb.isCancelled()) throw CancellationException("dibatalkan")
    }

    private fun even(v: Int) = max(2, v and 1.inv())

    fun run(input: Uri, output: FileDescriptor, opts: Options) {
        val retriever = MediaMetadataRetriever()
        val audioEx = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var encoder: Mp4Encoder? = null
        val cache = HashMap<Int, Bitmap>()
        var mid: Bitmap? = null

        try {
            cb.onProgress(0, "Membaca video…")
            retriever.setDataSource(ctx, input)
            val frameCount = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                ?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            require(frameCount > 1 && durationMs > 0) { "Video tidak bisa dibaca (jumlah frame/durasi tidak diketahui)" }
            val srcFps = frameCount * 1000.0 / durationMs

            cb.onProgress(0, "Memuat model AI…")
            val root = ModelInstaller.install(ctx)
            val rc = Native.nativeInit(
                ModelInstaller.rifeDir(root),
                if (opts.upscale) ModelInstaller.esrParam(root) else "",
                if (opts.upscale) ModelInstaller.esrBin(root) else "",
                ModelInstaller.ESR_SCALE,
            )
            when (rc) {
                Native.ERR_NO_VULKAN -> error("Perangkat ini tidak mendukung Vulkan (GPU), AI tidak bisa dijalankan")
                Native.ERR_LOAD_MODEL -> error("Gagal memuat model AI")
            }

            fun grab(i: Int): Bitmap {
                val f = retriever.getFrameAtIndex(i) ?: error("Gagal membaca frame $i")
                return if (f.config == Bitmap.Config.ARGB_8888) f
                else f.copy(Bitmap.Config.ARGB_8888, false).also { f.recycle() }
            }

            // --- tentukan ukuran keluaran dari frame pertama
            val first = grab(0)
            val srcW = first.width
            val srcH = first.height
            first.recycle()

            val doUpscale = opts.upscale && min(srcW, srcH) < opts.maxShortSide
            val scale = ModelInstaller.ESR_SCALE
            val baseW = if (doUpscale) srcW * scale else srcW
            val baseH = if (doUpscale) srcH * scale else srcH
            val shrink = if (min(baseW, baseH) > opts.maxShortSide && doUpscale)
                opts.maxShortSide.toDouble() / min(baseW, baseH) else 1.0
            val outW = even((baseW * shrink).toInt())
            val outH = even((baseH * shrink).toInt())

            fun prepare(i: Int): Bitmap {
                var bmp = grab(i)
                if (doUpscale) {
                    val up = Bitmap.createBitmap(bmp.width * scale, bmp.height * scale, Bitmap.Config.ARGB_8888)
                    if (!Native.nativeUpscale(bmp, up)) error("Upscale gagal pada frame $i")
                    bmp.recycle()
                    bmp = up
                }
                if (bmp.width != outW || bmp.height != outH) {
                    val s = Bitmap.createScaledBitmap(bmp, outW, outH, true)
                    if (s !== bmp) bmp.recycle()
                    bmp = s
                }
                return bmp
            }
            fun frame(i: Int): Bitmap = cache.getOrPut(i) { prepare(i) }

            // --- muxer + audio (track audio harus ditambahkan sebelum muxer dijalankan)
            val m = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            var audioTrack = -1
            audioEx.setDataSource(ctx, input, null)
            for (t in 0 until audioEx.trackCount) {
                val fmt = audioEx.getTrackFormat(t)
                if (fmt.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioEx.selectTrack(t)
                    audioTrack = runCatching { m.addTrack(fmt) }.getOrDefault(-1)
                    break
                }
            }

            val enc = Mp4Encoder(
                outW, outH, opts.targetFps, opts.bitrate,
                onFormat = { fmt ->
                    val track = m.addTrack(fmt)
                    m.start()
                    muxerStarted = true
                    track
                },
                writer = { track, buf, info -> m.writeSampleData(track, buf, info) },
            )
            encoder = enc

            mid = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val totalOut = floor(durationMs / 1000.0 * opts.targetFps).toInt()
            val t0 = System.nanoTime()

            for (j in 0 until totalOut) {
                checkCancel()
                val pos = j.toDouble() * srcFps / opts.targetFps
                var i = floor(pos).toInt()
                var frac = (pos - i).toFloat()
                if (i >= frameCount - 1) { i = frameCount - 1; frac = 0f }

                // buang frame lama dari cache
                val iter = cache.entries.iterator()
                while (iter.hasNext()) {
                    val e = iter.next()
                    if (e.key < i) { e.value.recycle(); iter.remove() }
                }

                val a = frame(i)
                val outBmp: Bitmap = when {
                    frac < 0.03f -> a
                    frac > 0.97f && i + 1 < frameCount -> frame(i + 1)
                    else -> {
                        val b = frame(i + 1)
                        if (!Native.nativeInterpolate(a, b, frac, mid!!)) error("Interpolasi gagal pada frame $j")
                        mid!!
                    }
                }
                enc.encode(outBmp, j * 1_000_000L / opts.targetFps)

                val done = j + 1
                val elapsed = (System.nanoTime() - t0) / 1e9
                val eta = (elapsed / done * (totalOut - done)).toLong()
                cb.onProgress(
                    (done * 100L / totalOut).toInt().coerceIn(0, 99),
                    "Frame $done/$totalOut · sisa ±%d:%02d".format(eta / 60, eta % 60),
                )
            }

            enc.finish()

            // --- salin audio asli
            if (audioTrack >= 0 && muxerStarted) {
                cb.onProgress(99, "Menyalin audio…")
                val buf = ByteBuffer.allocate(1 shl 20)
                val bi = MediaCodec.BufferInfo()
                while (true) {
                    checkCancel()
                    buf.clear()
                    val n = audioEx.readSampleData(buf, 0)
                    if (n < 0) break
                    bi.set(0, n, audioEx.sampleTime, audioEx.sampleFlags)
                    m.writeSampleData(audioTrack, buf, bi)
                    audioEx.advance()
                }
            }
            cb.onProgress(100, "Selesai")
        } finally {
            runCatching { encoder?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { audioEx.release() }
            runCatching { retriever.release() }
            cache.values.forEach { runCatching { it.recycle() } }
            runCatching { mid?.recycle() }
            Native.nativeRelease()
        }
    }
}
