package com.example.hd60

import android.Manifest
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.hd60.databinding.ActivityMainBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private var inputUri: Uri? = null
    private var resultUri: Uri? = null
    private var running = false

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            setInput(uri)
        }
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        b.btnPick.setOnClickListener { pick.launch(arrayOf("video/*")) }
        b.btnStart.setOnClickListener { start() }
        b.btnCancel.setOnClickListener {
            WorkManager.getInstance(this).cancelUniqueWork(ProcessWorker.UNIQUE_NAME)
        }
        b.btnOpen.setOnClickListener {
            resultUri?.let {
                startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(it, "video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            }
        }

        // tampilkan status pekerjaan (juga setelah aplikasi dibuka kembali)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WorkManager.getInstance(this@MainActivity)
                    .getWorkInfosForUniqueWorkFlow(ProcessWorker.UNIQUE_NAME)
                    .collect { list -> list.lastOrNull()?.let { render(it) } }
            }
        }
    }

    private fun setInput(uri: Uri) {
        inputUri = uri
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(this, uri)
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            val frames = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull() ?: 0
            val fps = if (dur > 0 && frames > 0) "%.1f".format(frames * 1000.0 / dur) else "?"
            b.txtInfo.text = "Input: ${w}×${h} · $fps fps · ${dur / 1000} dtk\nKeluaran: 60 fps HEVC, maks. 1080p"
        } catch (e: Exception) {
            b.txtInfo.text = "Video terpilih (info tidak terbaca)"
        } finally {
            r.release()
        }
        b.btnStart.isEnabled = !running
    }

    private fun start() {
        val uri = inputUri ?: return
        b.btnOpen.visibility = View.GONE
        val req = OneTimeWorkRequestBuilder<ProcessWorker>()
            .setInputData(
                workDataOf(
                    ProcessWorker.KEY_URI to uri.toString(),
                    ProcessWorker.KEY_UPSCALE to b.chkUpscale.isChecked,
                )
            )
            .build()
        WorkManager.getInstance(this)
            .enqueueUniqueWork(ProcessWorker.UNIQUE_NAME, ExistingWorkPolicy.REPLACE, req)
    }

    private fun render(info: WorkInfo) {
        when (info.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> {
                running = true
                b.btnStart.isEnabled = false
                b.btnCancel.isEnabled = true
                val p = info.progress.getInt(ProcessWorker.KEY_PROGRESS, 0)
                b.progress.progress = p
                b.txtStatus.text = info.progress.getString(ProcessWorker.KEY_MSG) ?: "Menunggu…"
            }
            WorkInfo.State.SUCCEEDED -> {
                running = false
                b.btnStart.isEnabled = inputUri != null
                b.btnCancel.isEnabled = false
                b.progress.progress = 100
                b.txtStatus.text = "Selesai. Tersimpan di Movies/HD60"
                resultUri = info.outputData.getString(ProcessWorker.KEY_OUT)?.let(Uri::parse)
                b.btnOpen.visibility = if (resultUri != null) View.VISIBLE else View.GONE
            }
            WorkInfo.State.FAILED -> {
                running = false
                b.btnStart.isEnabled = inputUri != null
                b.btnCancel.isEnabled = false
                b.txtStatus.text = "Gagal: " + (info.outputData.getString(ProcessWorker.KEY_ERR) ?: "tidak diketahui")
            }
            WorkInfo.State.CANCELLED -> {
                running = false
                b.btnStart.isEnabled = inputUri != null
                b.btnCancel.isEnabled = false
                b.progress.progress = 0
                b.txtStatus.text = "Dibatalkan"
            }
        }
    }
}
