package com.example.hd60

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.CancellationException

class ProcessWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    companion object {
        const val UNIQUE_NAME = "hd60-process"
        const val KEY_URI = "uri"
        const val KEY_UPSCALE = "upscale"
        const val KEY_PROGRESS = "progress"
        const val KEY_MSG = "msg"
        const val KEY_OUT = "out"
        const val KEY_ERR = "err"
        private const val CHANNEL = "hd60"
        private const val NOTIF_ID = 42
    }

    private var lastNotify = 0L

    override suspend fun getForegroundInfo(): ForegroundInfo = info("Menyiapkan…", 0)

    private fun info(text: String, percent: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Proses video", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val cancel = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setContentTitle("HD60 Video")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, percent, false)
            .addAction(android.R.drawable.ic_delete, "Batalkan", cancel)
            .build()
        return if (Build.VERSION.SDK_INT >= 29)
            ForegroundInfo(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTIF_ID, n)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        val input = Uri.parse(inputData.getString(KEY_URI) ?: return@withContext Result.failure())
        val upscale = inputData.getBoolean(KEY_UPSCALE, false)

        runCatching { setForeground(info("Menyiapkan…", 0)) }

        val resolver = applicationContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "HD60_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/HD60")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val outUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext Result.failure(workDataOf(KEY_ERR to "Tidak bisa membuat berkas keluaran"))

        try {
            val pfd = resolver.openFileDescriptor(outUri, "rw") ?: error("Tidak bisa membuka berkas keluaran")
            pfd.use {
                val pipeline = VideoPipeline(applicationContext, object : VideoPipeline.Callback {
                    override fun onProgress(percent: Int, message: String) {
                        setProgressAsync(workDataOf(KEY_PROGRESS to percent, KEY_MSG to message))
                        val now = System.currentTimeMillis()
                        if (now - lastNotify > 1500) {
                            lastNotify = now
                            setForegroundAsync(info(message, percent))
                        }
                    }

                    override fun isCancelled() = isStopped
                })
                pipeline.run(input, it.fileDescriptor, VideoPipeline.Options(upscale = upscale))
            }
            resolver.update(outUri, ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }, null, null)
            Result.success(workDataOf(KEY_OUT to outUri.toString()))
        } catch (e: CancellationException) {
            resolver.delete(outUri, null, null)
            throw e
        } catch (e: Throwable) {
            resolver.delete(outUri, null, null)
            Result.failure(workDataOf(KEY_ERR to (e.message ?: e.javaClass.simpleName)))
        }
    }
}
