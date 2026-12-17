package com.example.hd60

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat

/**
 * Encoder HEVC (fallback H.264) dengan timestamp per frame yang kita atur sendiri.
 * Frame masuk sebagai Bitmap, dikonversi ke YUV420 (BT.709, limited range).
 *
 * @param onFormat dipanggil sekali saat format keluaran siap; harus menambah track video ke
 *                 muxer, menjalankan muxer, lalu mengembalikan index track-nya.
 * @param writer   menulis sample terenkode ke muxer.
 */
class Mp4Encoder(
    private val width: Int,
    private val height: Int,
    fps: Int,
    bitrate: Int,
    private val onFormat: (MediaFormat) -> Int,
    private val writer: (Int, java.nio.ByteBuffer, MediaCodec.BufferInfo) -> Unit,
) {
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private val argb = IntArray(width * height)
    val mime: String

    init {
        require(width % 2 == 0 && height % 2 == 0) { "ukuran harus genap" }
        fun fmt(m: String) = MediaFormat.createVideoFormat(m, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }

        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val hevc = fmt(MediaFormat.MIMETYPE_VIDEO_HEVC)
        val chosen = if (list.findEncoderForFormat(hevc) != null) hevc else fmt(MediaFormat.MIMETYPE_VIDEO_AVC)
        mime = chosen.getString(MediaFormat.KEY_MIME)!!
        codec = MediaCodec.createByCodecName(list.findEncoderForFormat(chosen)!!)
        codec.configure(chosen, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    fun encode(bmp: Bitmap, ptsUs: Long) {
        require(bmp.width == width && bmp.height == height) { "ukuran frame tidak cocok" }
        bmp.getPixels(argb, 0, width, 0, 0, width, height)

        var index: Int
        while (true) {
            index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) break
            drain(false)
        }
        val image = codec.getInputImage(index) ?: error("getInputImage null")
        fillYuv(image)
        codec.queueInputBuffer(index, 0, width * height * 3 / 2, ptsUs, 0)
        drain(false)
    }

    fun finish() {
        var index: Int
        while (true) {
            index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) break
            drain(false)
        }
        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        drain(true)
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private fun drain(untilEos: Boolean) {
        while (true) {
            val out = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                out == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!untilEos) return
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> track = onFormat(codec.outputFormat)
                out >= 0 -> {
                    val buf = codec.getOutputBuffer(out)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && track >= 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        writer(track, buf, info)
                    }
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    private fun fillYuv(img: Image) {
        val yp = img.planes[0]; val up = img.planes[1]; val vp = img.planes[2]
        val yb = yp.buffer; val ub = up.buffer; val vb = vp.buffer
        val yRs = yp.rowStride; val yPs = yp.pixelStride
        val uRs = up.rowStride; val uPs = up.pixelStride
        val vRs = vp.rowStride; val vPs = vp.pixelStride

        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                var rs = 0; var gs = 0; var bs = 0
                for (dy in 0..1) {
                    val rowBase = (y + dy) * width
                    for (dx in 0..1) {
                        val c = argb[rowBase + x + dx]
                        val r = (c shr 16) and 0xFF
                        val g = (c shr 8) and 0xFF
                        val b = c and 0xFF
                        val yy = ((47 * r + 157 * g + 16 * b + 128) shr 8) + 16
                        yb.put((y + dy) * yRs + (x + dx) * yPs, yy.toByte())
                        rs += r; gs += g; bs += b
                    }
                }
                val r = rs shr 2; val g = gs shr 2; val b = bs shr 2
                val u = ((-26 * r - 87 * g + 112 * b + 128) shr 8) + 128
                val v = ((112 * r - 102 * g - 10 * b + 128) shr 8) + 128
                ub.put((y / 2) * uRs + (x / 2) * uPs, u.toByte())
                vb.put((y / 2) * vRs + (x / 2) * vPs, v.toByte())
                x += 2
            }
            y += 2
        }
    }
}
