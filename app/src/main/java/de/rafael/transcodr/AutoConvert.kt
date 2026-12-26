package de.rafael.transcodr

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import kotlin.concurrent.thread

/**
 * Auto mode: a JobScheduler job with a MediaStore content trigger fires when
 * new videos appear (optionally only while charging). It probes them, queues
 * the ones the phone can't play with the main screen's current preset, and
 * starts the conversion service. Content-trigger jobs fire once, so every run
 * schedules the next; a boot receiver re-arms it after a restart.
 *
 * Starting a foreground service from the background is only allowed when the
 * app is exempt from battery optimisation; otherwise the user gets a
 * notification that opens the app (which then starts the queue).
 */
object AutoConvert {
    private const val JOB_ID = 42

    fun schedule(context: Context) {
        val s = Settings(context)
        val js = context.getSystemService(JobScheduler::class.java)
        if (!s.autoMode) { js.cancel(JOB_ID); return }
        val info = JobInfo.Builder(JOB_ID, ComponentName(context, AutoJob::class.java))
            .addTriggerContentUri(JobInfo.TriggerContentUri(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
            .setTriggerContentUpdateDelay(10_000)   // let the Creators' App finish writing
            .setTriggerContentMaxDelay(120_000)
            .setRequiresCharging(s.autoOnlyCharging)
            .build()
        js.schedule(info)
    }

    /** Videos added since the last scan that aren't ours. */
    fun scan(context: Context): Int {
        val s = Settings(context)
        if (context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) return 0
        val since = s.autoLastScan
        var newest = since
        var queued = 0
        val cols = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.RELATIVE_PATH)
        context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols,
            "${MediaStore.Video.Media.DATE_ADDED} > ? AND ${MediaStore.Video.Media.IS_PENDING} = 0",
            arrayOf(since.toString()), "${MediaStore.Video.Media.DATE_ADDED} ASC",
        )?.use { c ->
            while (c.moveToNext()) {
                newest = maxOf(newest, c.getLong(2))
                if (c.getString(3)?.startsWith("Movies/Transcodr") == true) continue
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                val info = Probe.run(context, uri).getOrNull() ?: continue
                if (info.playsOnPhone) continue
                val job = Jobs.add(uri, c.getString(1)) ?: continue
                Jobs.update(job.id) {
                    it.copy(info = info, auto = true, preset = s.preset,
                        custom = if (s.separateChoice) s.custom else null, state = JobState.Queued)
                }
                queued++
            }
        }
        s.autoLastScan = newest
        return queued
    }

    fun startOrNotify(context: Context, queued: Int) {
        if (queued == 0) return
        try {
            TranscodeService.start(context)
        } catch (e: Exception) {
            // Not allowed from the background (battery optimisation on): ask the user to open the app.
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("auto", tr("New clips", "Neue Clips"), NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, 3,
                Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_START_QUEUE, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            nm.notify(3, Notification.Builder(context, "auto")
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(if (queued == 1) tr("1 new clip to convert", "1 neuer Clip zum Umwandeln") else tr("$queued new clips to convert", "$queued neue Clips zum Umwandeln"))
                .setContentText(tr("Tap to start. Allow Transcodr to run unrestricted to skip this step.", "Zum Starten tippen. Mit uneingeschränkter Akkunutzung entfällt dieser Schritt."))
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }
}

class AutoJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Diag.init(this)
        thread(name = "auto-scan") {
            val n = runCatching { AutoConvert.scan(this) }.onFailure { Diag.log("auto scan failed: ${Diag.stack(it)}") }.getOrDefault(0)
            Diag.log("auto scan: $n queued")
            AutoConvert.startOrNotify(this, n)
            jobFinished(params, false)
            AutoConvert.schedule(this)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) AutoConvert.schedule(context)
    }
}
