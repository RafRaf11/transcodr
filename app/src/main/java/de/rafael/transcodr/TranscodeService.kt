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
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFprobeKit
import java.io.File
import java.time.Instant

/**
 * Works through [Jobs] one clip at a time. Foreground so Android doesn't kill
 * a 20-minute 4K conversion; a partial wake lock keeps the CPU awake.
 */
class TranscodeService : Service() {

    /**
     * One worker: two conversions at once (tried in v1.1.0-rc1) made the phone
     * sluggish, since FFmpeg's software decode already uses most cores.
     */
    private val workers = java.util.concurrent.atomic.AtomicInteger(0)
    private val engines = java.util.concurrent.ConcurrentHashMap<Long, Engine>()
    private val autoDone = java.util.concurrent.atomic.AtomicInteger(0)
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        Diag.beginRun()
        Diag.log("service onCreate, SDK ${Build.VERSION.SDK_INT}")
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, tr("Conversion progress", "Fortschritt der Umwandlung"), NotificationManager.IMPORTANCE_LOW)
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
        startForeground(NOTIF_ID, notification(tr("Starting…", "Startet …"), null, -1), type)
        Diag.log("startForeground ok (type $type)")
        val want = 1
        while (true) {
            val n = workers.get()
            if (n >= want || Jobs.nextQueued() == null && n > 0) break
            if (workers.compareAndSet(n, n + 1)) Thread(::loop, "transcode-${n + 1}").start()
        }
        return START_NOT_STICKY
    }

    private fun cancel(id: Long) {
        val job = Jobs.get(id) ?: return
        val engine = engines[id]
        if (engine != null) {
            engine.cancel()
        } else if (job.state == JobState.Queued) {
            Jobs.setState(id, JobState.Cancelled)
        }
    }

    private fun loop() {
        synchronized(wakeLock) { if (!wakeLock.isHeld) wakeLock.acquire(6 * 60 * 60 * 1000L) }
        try {
            while (true) {
                val job = Jobs.claimNext() ?: break
                runJob(job)
            }
        } finally {
            if (workers.decrementAndGet() == 0) {
                synchronized(wakeLock) { if (wakeLock.isHeld) wakeLock.release() }
                Diag.log("queue empty, stopping")
                Diag.endRun()
                val n = autoDone.getAndSet(0)
                if (n > 0) notifyAutoDone(n)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    /** Auto mode: one notification when its conversions are finished. */
    private fun notifyAutoDone(n: Int) {
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(DONE_CHANNEL, tr("Finished conversions", "Fertige Umwandlungen"), NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(DONE_ID, Notification.Builder(this, DONE_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(if (n == 1) tr("1 clip converted", "1 Clip umgewandelt") else tr("$n clips converted", "$n Clips umgewandelt"))
            .setContentText(tr("Saved in Movies/Transcodr", "Gespeichert in Movies/Transcodr"))
            .setContentIntent(open).setAutoCancel(true).build())
    }

    private fun runJob(job: Job) {
        val info = job.effectiveInfo ?: return Jobs.setState(job.id, JobState.Failed(tr("Not probed", "Nicht gelesen")))
        val started = System.currentTimeMillis()
        val work = File(cacheDir, "job_${job.id}").apply { deleteRecursively(); mkdirs() }
        val source = job.info!!
        val out = File(work, "out.mp4")
        try {
            // Muxed file + final file + gallery copy exist at the same time.
            val spec = job.spec()!!
            val need = Presets.estimatedOutputBytes(spec, info.durationSec) * 3
            val free = StatFs(cacheDir.path).availableBytes
            if (free < need) {
                Jobs.setState(job.id, JobState.Failed(
                    tr("Not enough free space: need ~${formatBytes(need)}, have ${formatBytes(free)}", "Zu wenig Speicher: ~${formatBytes(need)} nötig, ${formatBytes(free)} frei")))
                return
            }
            Jobs.setState(job.id, JobState.Running(0f, 0f, null))
            Diag.log("job ${job.id} ${job.name}: ${source.summary()} transfer=${source.colorTransfer}" +
                (if (job.effects.any) " effects: ${job.effects.summary()}" else ""))
            val engine = Engine(this) { Diag.log("[${job.id}] $it") }
            engines[job.id] = engine
            // Progress counts decoded source frames (slow motion keeps all of them).
            val totalFrames = job.sourceSeconds!! * (if (job.effects.slowMo > 1) source.fps else spec.fps)
            var lastNotify = 0L
            var paused = false
            var last = JobState.Running(0f, 0f, null)
            // 8-bit outputs can't carry HLG: convert to normal colours instead of mislabelling.
            val autoHlg = source.isHlg && !spec.tenBit && job.effects.color == ColorFix.NONE
            val fx = if (autoHlg) job.effects.copy(color = ColorFix.HLG) else job.effects
            val outInfo = if (autoHlg) info.copy(colorTransfer = "bt709") else info
            val used = engine.run(job.uri, source, outInfo, spec, work, out,
                limitSec = job.trim?.let { it.endInclusive - it.start }, startSec = job.trimStart,
                effects = fx, totalFrames = totalFrames.coerceAtLeast(1.0),
                onPaused = { p ->
                    paused = p
                    last = last.copy(paused = p)
                    Jobs.setState(job.id, last)
                    notify(job, last.progress, 0f, null, hotPause = p)
                },
            ) { p, fps ->
                val elapsed = (System.currentTimeMillis() - started) / 1000.0
                val eta = if (p > 0.02f && !paused) ((elapsed / p) - elapsed).toLong() else null
                last = JobState.Running(p, fps, eta, paused)
                Jobs.setState(job.id, last)
                val now = System.currentTimeMillis()
                if (now - lastNotify > 1000) { lastNotify = now; notify(job, p, fps, eta) }
            }
            Jobs.setState(job.id, JobState.Saving)
            val check = runCatching { keyframeCheck(out, info.durationSec) }
                .getOrElse { "check failed: ${describe(it)}" }
            Diag.log("output check: $check")
            val uri = saveToGallery(out, outputName(job.name, job.suffix), info, job.trimStart)
            Jobs.setState(job.id, JobState.Done(uri, out.length(), (System.currentTimeMillis() - started) / 1000,
                used + (if (job.effects.any) " · ${job.effects.summary()}" else "") +
                    if (job.custom == null) whatsappNote(job.preset, out.length()) else ""))
            if (job.auto) autoDone.incrementAndGet()
        } catch (e: Engine.Cancelled) {
            Diag.log("job cancelled")
            Jobs.setState(job.id, JobState.Cancelled)
        } catch (e: Throwable) {
            Diag.log("job failed: ${Diag.stack(e)}")
            Jobs.setState(job.id, JobState.Failed(describe(e)))
        } finally {
            work.deleteRecursively()
            engines.remove(job.id)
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
    private fun saveToGallery(file: File, name: String, info: ClipInfo, startSec: Double = 0.0): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Transcodr")
            put(MediaStore.Video.Media.IS_PENDING, 1)
            takenMillis(info.creationTime)?.let { put(MediaStore.Video.Media.DATE_TAKEN, it + (startSec * 1000).toLong()) }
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

    private fun whatsappNote(preset: Preset, bytes: Long): String = when {
        preset == Preset.WHATSAPP_DOC -> "\n" + tr("In WhatsApp: 📎 → Document, then pick this file", "In WhatsApp: 📎 → Dokument, dann diese Datei wählen")
        preset != Preset.WHATSAPP -> ""
        bytes <= 100_000_000L -> "\n" + tr("Fits WhatsApp HD: share, then pick HD quality", "Passt in WhatsApp HD: teilen, dann HD-Qualität wählen")
        else -> "\n" + tr("Over 100 MB: WhatsApp will compress it again, or send as document", "Über 100 MB: WhatsApp komprimiert es neu, oder als Dokument senden")
    }

    private fun outputName(source: String, suffix: String): String =
        source.substringBeforeLast('.') + "_$suffix.mp4"

    private fun notify(job: Job, progress: Float, fps: Float, eta: Long?, hotPause: Boolean = false) {
        val text = if (hotPause) "${(progress * 100).toInt()} % · " + tr("paused: phone is too hot, continues when cooler", "Pause: Handy ist zu heiß, geht nach dem Abkühlen weiter")
            else progressText(progress, fps, eta)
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
            b.addAction(Notification.Action.Builder(null, tr("Cancel", "Abbrechen"), cancel).build())
        }
        return b.build()
    }

    companion object {
        private const val CHANNEL = "progress"
        private const val NOTIF_ID = 1
        private const val DONE_ID = 2
        private const val DONE_CHANNEL = "done"
        const val ACTION_CANCEL = "de.rafael.transcodr.CANCEL"
        const val EXTRA_JOB = "job"

        fun start(context: Context) =
            context.startForegroundService(Intent(context, TranscodeService::class.java))

        fun cancelIntent(context: Context, jobId: Long) =
            Intent(context, TranscodeService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_JOB, jobId)
    }
}
