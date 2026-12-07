package de.rafael.transcodr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import android.provider.MediaStore
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch

/**
 * Works through [Jobs] one clip at a time. Foreground so Android doesn't kill
 * a 20-minute 4K conversion; a partial wake lock keeps the CPU awake.
 */
class TranscodeService : Service() {

    @Volatile private var worker: Thread? = null
    @Volatile private var currentSession: FFmpegSession? = null
    @Volatile private var currentJobId: Long = -1
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        Diag.beginRun()
        Diag.log("service onCreate, SDK ${Build.VERSION.SDK_INT}")
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Conversion progress", NotificationManager.IMPORTANCE_LOW)
        )
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Transcodr:convert")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val id = intent.getLongExtra(EXTRA_JOB, -1)
            cancel(id)
            return START_NOT_STICKY
        }
        Diag.log("onStartCommand action=${intent?.action}")
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        startForeground(NOTIF_ID, notification("Starting…", null, -1), type)
        Diag.log("startForeground ok (type $type)")
        if (worker == null) {
            worker = Thread(::loop, "transcode").also { it.start() }
        }
        return START_NOT_STICKY
    }

    private fun cancel(id: Long) {
        val job = Jobs.get(id) ?: return
        if (id == currentJobId) {
            currentSession?.let { FFmpegKit.cancel(it.sessionId) }
        } else if (job.state == JobState.Queued) {
            Jobs.setState(id, JobState.Cancelled)
        }
    }

    private fun loop() {
        wakeLock.acquire(6 * 60 * 60 * 1000L)
        try {
            while (true) {
                val job = Jobs.nextQueued() ?: break
                runJob(job)
            }
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
            Diag.log("queue empty, stopping")
            Diag.endRun()
            worker = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun runJob(job: Job) {
        val info = job.info ?: return Jobs.setState(job.id, JobState.Failed("Not probed"))
        currentJobId = job.id
        val started = System.currentTimeMillis()
        val tmp = File(cacheDir, "out_${job.id}.mp4")
        tmp.delete()
        try {
            // The output exists twice for a moment (cache, then gallery copy).
            val need = Presets.estimatedOutputBytes(info) * 2
            val free = StatFs(cacheDir.path).availableBytes
            if (free < need) {
                Jobs.setState(job.id, JobState.Failed(
                    "Not enough free space: need ~${formatBytes(need)}, have ${formatBytes(free)}"))
                return
            }

            Jobs.setState(job.id, JobState.Running(0f, 0f, null))
            val input = FFmpegKitConfig.getSafParameterForRead(this, job.uri)
            val args = Presets.phone(input, tmp.path, info)
            Diag.log("job ${job.id} ${job.name}: ${info.summary()}")
            Diag.log("ffmpeg " + args.joinToString(" "))
            val log = ArrayDeque<String>()
            val done = CountDownLatch(1)
            val durationMs = info.durationSec * 1000
            var lastNotify = 0L
            currentSession = FFmpegKit.executeWithArgumentsAsync(
                args.toTypedArray(),
                { done.countDown() },
                { l -> Diag.log("ff: " + l.message.trimEnd()); synchronized(log) { log.addLast(l.message); while (log.size > 40) log.removeFirst() } },
                { s ->
                    val p = if (durationMs > 0) (s.time / durationMs).toFloat().coerceIn(0f, 1f) else 0f
                    val elapsed = (System.currentTimeMillis() - started) / 1000.0
                    val eta = if (p > 0.02f) ((elapsed / p) - elapsed).toLong() else null
                    Jobs.setState(job.id, JobState.Running(p, s.videoFps, eta))
                    val now = System.currentTimeMillis()
                    if (now - lastNotify > 1000) {
                        lastNotify = now
                        notify(job, p, s.videoFps, eta)
                    }
                },
            )
            done.await()
            Diag.log("ffmpeg finished: rc=${currentSession?.returnCode}")
            val session = currentSession!!
            when {
                ReturnCode.isCancel(session.returnCode) -> {
                    Jobs.setState(job.id, JobState.Cancelled); return
                }
                !ReturnCode.isSuccess(session.returnCode) -> {
                    val tail = synchronized(log) { log.joinToString("").lines().filter { it.isNotBlank() }.takeLast(6) }
                    Jobs.setState(job.id, JobState.Failed(tail.joinToString("\n").ifBlank { "FFmpeg failed (${session.returnCode})" }))
                    return
                }
            }

            Jobs.setState(job.id, JobState.Saving)
            val check = runCatching { keyframeCheck(tmp, info.durationSec) }
                .getOrElse { "check failed: ${describe(it)}" }
            Diag.log("output check: $check")
            val out = saveToGallery(tmp, outputName(job.name), info)
            Jobs.setState(job.id, JobState.Done(out, tmp.length(), (System.currentTimeMillis() - started) / 1000, check))
        } catch (e: Throwable) {
            Diag.log("job failed: ${Diag.stack(e)}")
            Jobs.setState(job.id, JobState.Failed(describe(e)))
        } finally {
            tmp.delete()
            currentSession = null
            currentJobId = -1
        }
    }

    /** Reads the packet index only (no decoding), so it takes a second or two. */
    private fun keyframeCheck(file: File, durationSec: Double): String {
        val s = FFprobeKit.executeWithArguments(arrayOf(
            "-v", "error", "-select_streams", "v:0",
            "-show_entries", "packet=pts_time,flags", "-of", "csv=p=0", file.path))
        return KeyframeStats.parse(s.output ?: "", durationSec).toString()
    }

    /** Copies the finished file into Movies/Transcodr, hidden until complete. */
    private fun saveToGallery(file: File, name: String, info: ClipInfo): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Transcodr")
            put(MediaStore.Video.Media.IS_PENDING, 1)
            takenMillis(info.creationTime)?.let { put(MediaStore.Video.Media.DATE_TAKEN, it) }
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("Could not create the gallery entry")
        try {
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    private fun takenMillis(iso: String?): Long? =
        iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    private fun outputName(source: String): String =
        source.substringBeforeLast('.') + "_phone.mp4"

    private fun notify(job: Job, progress: Float, fps: Float, eta: Long?) {
        val thermal = getSystemService(PowerManager::class.java).currentThermalStatus
        val hot = if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) " · phone is hot" else ""
        val text = progressText(progress, fps, eta) + hot
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, notification(job.name, text, (progress * 1000).toInt(), job.id))
    }

    private fun notification(title: String, text: String?, progress: Int, jobId: Long = -1): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        text?.let { b.setContentText(it) }
        if (progress >= 0) b.setProgress(1000, progress, false) else b.setProgress(0, 0, true)
        if (jobId >= 0) {
            val cancel = PendingIntent.getService(
                this, 1, cancelIntent(this, jobId),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, "Cancel", cancel).build())
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "progress"
        private const val NOTIF_ID = 1
        const val ACTION_CANCEL = "de.rafael.transcodr.CANCEL"
        const val EXTRA_JOB = "job"

        fun start(context: Context) =
            context.startForegroundService(Intent(context, TranscodeService::class.java))

        fun cancelIntent(context: Context, jobId: Long) =
            Intent(context, TranscodeService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_JOB, jobId)
    }
}
