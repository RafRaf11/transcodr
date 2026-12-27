package de.rafael.transcodr

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.concurrent.thread


class MainActivity : ComponentActivity() {

    private val autoMode = mutableStateOf(false)
    private var trashJobId = -1L

    /** Auto mode needs to read the gallery's videos. */
    private val videoPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) enableAutoMode() else {
            autoMode.value = false
            Toast.makeText(this, tr("Auto mode needs access to videos", "Die Automatik braucht Zugriff auf Videos"), Toast.LENGTH_LONG).show()
        }
    }

    private val trashRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == RESULT_OK) Jobs.update(trashJobId) { it.copy(originalTrashed = true) }
    }

    private fun setAutoMode(on: Boolean) {
        if (!on) {
            autoMode.value = false
            Settings(this).autoMode = false
            AutoConvert.schedule(this)
            return
        }
        autoMode.value = true
        if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED) enableAutoMode()
        else videoPermission.launch(Manifest.permission.READ_MEDIA_VIDEO)
    }

    private fun enableAutoMode() {
        val s = Settings(this)
        s.autoMode = true
        // Only clips recorded from now on, not the whole library.
        s.autoLastScan = System.currentTimeMillis() / 1000
        AutoConvert.schedule(this)
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            // Without this, Android won't let a background job start the conversion service.
            runCatching {
                startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")))
            }
        }
    }

    /** Moves the camera original to the bin (system confirmation dialog). */
    private fun trashOriginal(job: Job) {
        // createTrashRequest only takes MediaStore item URIs (…/video/media/<id>); shared or
        // picked URIs often aren't (picker, documents, other apps' providers) and made it throw.
        val candidates = mediaUriCandidates(job)
        Diag.log("trash ${job.name}: uri=${job.uri} candidates=$candidates")
        for (media in candidates) {
            try {
                val pi = MediaStore.createTrashRequest(contentResolver, listOf(media), true)
                trashJobId = job.id
                trashRequest.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                return
            } catch (e: Exception) {
                Diag.log("trash request for $media failed: ${describe(e)}")
            }
        }
        val needsAccess = checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED
        if (needsAccess) {
            trashJobId = job.id
            trashAccess.launch(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            Toast.makeText(this, tr("Can't find the original in the gallery", "Das Original ist nicht in der Galerie zu finden"), Toast.LENGTH_LONG).show()
        }
    }

    /** Asked only when the original can't be found otherwise; retries the lookup by name and size. */
    private val trashAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val job = Jobs.get(trashJobId)
        if (ok && job != null) trashOriginal(job)
        else Toast.makeText(this, tr("Needs access to videos to find the original", "Braucht Zugriff auf Videos, um das Original zu finden"), Toast.LENGTH_LONG).show()
    }

    /** MediaStore item URIs that may be the job's original, best guess first. */
    private fun mediaUriCandidates(job: Job): List<Uri> = buildList {
        val uri = job.uri
        fun isItem(u: Uri) = u.authority == MediaStore.AUTHORITY && u.lastPathSegment?.toLongOrNull() != null &&
            u.pathSegments.none { it.contains("picker") }
        if (isItem(uri)) add(uri)
        runCatching { MediaStore.getMediaUri(this@MainActivity, uri) }.getOrNull()?.takeIf(::isItem)?.let(::add)
        // Shared through a picker or another app's provider: look it up by name and size (needs video access).
        if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED) {
            val size = job.info?.sizeBytes
            runCatching {
                contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.SIZE),
                    "${MediaStore.Video.Media.DISPLAY_NAME} = ?", arrayOf(job.name), null)?.use { c ->
                    while (c.moveToNext()) {
                        // Size from ffprobe can differ slightly from MediaStore's; accept within 1 %.
                        val s = c.getLong(1)
                        if (size == null || kotlin.math.abs(s - size) <= size / 100)
                            add(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(0)))
                    }
                }
            }
        }
    }.distinct()

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            addClip(uri)
        }
    }

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Diag.init(this)
        val crash = Diag.crashReport(this)
        notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        handleShare(intent)
        val settings0 = Settings(this)
        autoMode.value = settings0.autoMode
        if (settings0.autoMode) {
            AutoConvert.schedule(this)
            // Clips auto mode found while it couldn't start the service.
            thread(name = "auto-scan") { AutoConvert.startOrNotify(this, AutoConvert.scan(this)) }
        }
        if (intent?.getBooleanExtra(EXTRA_START_QUEUE, false) == true || Jobs.nextQueued() != null) TranscodeService.start(this)
        setContent { CompactScale {
            val dark = Look.dark
            if (Palette.dark != dark) Palette.dark = dark
            NightlineTheme(compactTypography()) {
                val jobs by Jobs.all.collectAsState()
                var report by remember { mutableStateOf(crash) }
                val prefs = remember { getSharedPreferences("ui", MODE_PRIVATE) }
                val settings = remember { Settings(this) }
                var technicalNames by remember { mutableStateOf(settings.technicalNames) }
                var showSettings by rememberSaveable { mutableStateOf(false) }
                var separateChoice by remember { mutableStateOf(settings.separateChoice) }
                var customChoice by remember { mutableStateOf(settings.custom) }
                val custom = if (separateChoice) customChoice else null
                if (showSettings) {
                    Column(Modifier.background(Navy).safeDrawingPadding()) { SettingsScreen(
                        technicalNames = technicalNames,
                        onTechnicalNames = { technicalNames = it; settings.technicalNames = it },
                        separateChoice = separateChoice,
                        onSeparateChoice = { separateChoice = it; settings.separateChoice = it },
                        settings = settings,
                        autoMode = autoMode.value,
                        onAutoMode = ::setAutoMode,
                        onClose = { showSettings = false },
                    ) }
                    return@NightlineTheme
                }
                var preset by remember {
                    mutableStateOf(runCatching { Preset.valueOf(prefs.getString("preset", "")!!) }.getOrDefault(Preset.PHONE))
                }
                fun wanted(j: Job) = j.state == JobState.Ready && j.info != null &&
                    (custom != null || preset != Preset.PHONE || j.info.playsOnPhone == false || j.effects.any)
                Screen(
                    jobs = jobs,
                    preset = preset,
                    custom = custom,
                    onCustom = { customChoice = it; settings.custom = it },
                    technicalNames = technicalNames,
                    onSettings = { showSettings = true },
                    onPreset = { preset = it; prefs.edit().putString("preset", it.name).apply() },
                    pending = jobs.count(::wanted),
                    crashReport = report,
                    onCopyReport = {
                        getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Transcodr crash", report))
                    },
                    onDismissReport = { report = null },
                    onAdd = { pick.launch(arrayOf("video/*")) },
                    onConvert = { id ->
                        Jobs.update(id) { it.copy(preset = preset, custom = custom, state = JobState.Queued) }
                        TranscodeService.start(this)
                    },
                    onConvertAll = {
                        jobs.filter(::wanted)
                            .forEach { j -> Jobs.update(j.id) { it.copy(preset = preset, custom = custom, state = JobState.Queued) } }
                        TranscodeService.start(this)
                    },
                    onCancel = { job ->
                        if (job.state is JobState.Queued) Jobs.setState(job.id, JobState.Cancelled)
                        else startService(TranscodeService.cancelIntent(this, job.id))
                    },
                    onRemove = { Jobs.remove(it) },
                    offerTrash = settings.offerTrash,
                    onTrash = ::trashOriginal,
                    onCopyLog = {
                        getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Transcodr log", Diag.currentLog()))
                    },
                    onShare = { share(it) },
                    onOpen = { open(it) },
                )
                if (settings.askSlowMo) SlowMoQuestion(jobs.filter { it.asksSlowMo })
            }
        }
    } }

    companion object {
        const val EXTRA_START_QUEUE = "start_queue"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
        if (intent.getBooleanExtra(EXTRA_START_QUEUE, false)) TranscodeService.start(this)
    }

    private fun handleShare(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND ->
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let(::addClip)
            Intent.ACTION_SEND_MULTIPLE ->
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.forEach(::addClip)
        }
    }

    private fun addClip(uri: Uri) {
        val job = Jobs.add(uri, displayName(uri)) ?: return
        thread(name = "probe") {
            Probe.run(this, uri).fold(
                onSuccess = { info -> Jobs.update(job.id) { it.copy(info = info, state = JobState.Ready) } },
                onFailure = { e -> Jobs.setState(job.id, JobState.ProbeFailed(describe(e))) },
            )
        }
    }

    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment ?: "clip.mp4"

    private fun share(uri: Uri) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }

    private fun open(uri: Uri) {
        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}

@Composable
private fun Screen(
    jobs: List<Job>,
    preset: Preset,
    custom: Custom?,
    onCustom: (Custom) -> Unit,
    technicalNames: Boolean,
    onSettings: () -> Unit,
    onPreset: (Preset) -> Unit,
    pending: Int,
    crashReport: String?,
    onCopyReport: () -> Unit,
    onDismissReport: () -> Unit,
    onAdd: () -> Unit,
    onConvert: (Long) -> Unit,
    onConvertAll: () -> Unit,
    onCancel: (Job) -> Unit,
    onRemove: (Long) -> Unit,
    onCopyLog: () -> Unit,
    onShare: (Uri) -> Unit,
    onOpen: (Uri) -> Unit,
    offerTrash: Boolean,
    onTrash: (Job) -> Unit,
) {
  Column(Modifier.fillMaxSize().background(Navy).safeDrawingPadding()) {
    AppBar("Transcodr", onSettings) {
        if (pending > 1) TextButton(onClick = onConvertAll) { Text(tr("Convert all ($pending)", "Alle umwandeln ($pending)")) }
        Button(onClick = onAdd, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
            modifier = Modifier.height(36.dp)) { Text(tr("+ Add", "+ Clip")) }
    }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (custom != null) {
            ChipRow(Codec.entries, custom.codec, { it.label }) { onCustom(custom.copy(codec = it)) }
            ChipRow(Resolution.entries, custom.resolution, { it.label }) { onCustom(custom.copy(resolution = it)) }
            Text("${custom.label}: " + tr("original frame rate", "ursprüngliche Bildrate") + (if (custom.codec == Codec.AVC) " (max. 60)" else "") +
                tr(", bitrate from resolution and frame rate", ", Bitrate nach Auflösung und Bildrate"), color = Teal.copy(alpha = 0.85f), fontSize = 12.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        } else {
            ChipRow(Preset.entries, preset, { it.chipLabel(technicalNames) }, onPreset)
            Text(preset.description, color = Teal.copy(alpha = 0.85f), fontSize = 12.sp, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
        }
        crashReport?.let { r ->
            Card(colors = CardDefaults.cardColors(containerColor = NavyCard), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(tr("Transcodr crashed last time", "Transcodr ist beim letzten Mal abgestürzt"), color = Amber, fontWeight = FontWeight.SemiBold)
                    Text(r.lines().take(3).joinToString("\n"), color = Ink.copy(alpha = 0.75f), fontSize = 12.sp)
                    Row {
                        Button(onClick = onCopyReport) { Text(tr("Copy log", "Protokoll kopieren")) }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onDismissReport) { Text(tr("Dismiss", "Ausblenden")) }
                    }
                }
            }
        }
        if (jobs.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(tr("Share clips from the gallery or the Creators' App,\nor tap + Add.", "Teile Clips aus der Galerie oder der Creators' App\noder tippe auf „+ Clip“."),
                    color = Ink.copy(alpha = 0.6f))
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(jobs, key = { it.id }) { job ->
                JobCard(job, preset, custom, onConvert, onCancel, onRemove, onCopyLog, onShare, onOpen, technicalNames, offerTrash, onTrash)
            }
        }
    }
  }
}

@Composable
private fun JobCard(
    job: Job,
    preset: Preset,
    custom: Custom?,
    onConvert: (Long) -> Unit,
    onCancel: (Job) -> Unit,
    onRemove: (Long) -> Unit,
    onCopyLog: () -> Unit,
    onShare: (Uri) -> Unit,
    onOpen: (Uri) -> Unit,
    technicalNames: Boolean,
    offerTrash: Boolean,
    onTrash: (Job) -> Unit,
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = NavyCard),
        modifier = Modifier.fillMaxWidth(),
    ) {
        var trimming by remember(job.id) { mutableStateOf(false) }
        var options by remember(job.id) { mutableStateOf(false) }
        val editable = job.state == JobState.Ready || job.state == JobState.Cancelled || job.state is JobState.Failed
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(job.name, color = Ink, fontWeight = FontWeight.SemiBold)
            job.info?.let { info ->
                Text(info.summary(), color = Ink.copy(alpha = 0.75f), fontSize = 13.sp)
                info.profile?.let { Text(tr("Profile", "Profil") + ": ${profileName(info.videoCodec, it)}" + (if (info.rotation != 0) tr(" · rotated ${info.rotation}°", " · um ${info.rotation}° gedreht") else ""), color = Ink.copy(alpha = 0.5f), fontSize = 12.sp) }
                if (job.state is JobState.Queued || job.state is JobState.Running || job.state is JobState.Done) {
                    Text(job.targetLabel, color = Ink.copy(alpha = 0.5f), fontSize = 12.sp)
                }
                job.trim?.let { t ->
                    Text("✂ ${formatTime(t.start)} – ${formatTime(t.endInclusive)} (${formatTime(t.endInclusive - t.start)})",
                        color = Amber, fontSize = 13.sp)
                }
                if (job.effects.any) Text("✦ ${job.effects.summary()}", color = Amber, fontSize = 13.sp)
                if (trimming && editable) {
                    TrimEditor(job, onTrim = { r -> Jobs.update(job.id) { it.copy(trim = r) } }, onClose = { trimming = false })
                }
                if (options && editable) ClipOptions(job, onClose = { options = false })
                val eff = job.effectiveInfo ?: info
                if (job.state == JobState.Ready && custom == null) {
                    // Expected size for every preset, to compare before choosing.
                    Text(tr("Sizes: ", "Größen: ") + Preset.entries.joinToString(" · ") { p ->
                        val sp = Presets.spec(p, eff)
                        "${p.chipLabel(technicalNames)} ~${formatBytes(((sp.videoBitrate + sp.audioBitrate) / 8.0 * eff.durationSec).toLong())}"
                    }, color = Ink.copy(alpha = 0.55f), fontSize = 12.sp)
                }
                if (job.state == JobState.Ready && (custom != null || preset != Preset.PHONE || job.trim != null || job.effects.any)) {
                    val spec = custom?.let { CustomSpecs.spec(it, eff) } ?: Presets.spec(preset, eff)
                    Text("→ ${spec.width}×${spec.height} @ ${formatFps(Math.round(spec.fps * 100) / 100.0)} fps, " +
                        "${spec.videoBitrate / 1000} kbit/s · ~${formatBytes(((spec.videoBitrate + spec.audioBitrate) / 8.0 * eff.durationSec).toLong())}", color = Teal, fontSize = 13.sp)
                    spec.warning?.let { Text(it, color = Amber, fontSize = 13.sp) }
                } else if (job.state == JobState.Ready) {
                    if (info.playsOnPhone) Text(tr("Plays on the phone already", "Läuft auf dem Handy schon so"), color = Teal, fontSize = 13.sp)
                    else Text(tr("Needs conversion: no hardware decoder for this", "Muss umgewandelt werden: Das Handy kann das nicht abspielen"), color = Amber, fontSize = 13.sp)
                }
            }
            when (val s = job.state) {
                JobState.Probing -> Text(tr("Reading file…", "Liest die Datei …"), color = Ink.copy(alpha = 0.6f))
                is JobState.ProbeFailed -> Text(tr("Can't read: ${s.message}", "Nicht lesbar: ${s.message}"), color = Amber)
                JobState.Queued -> Text(tr("Waiting…", "Wartet …"), color = Ink.copy(alpha = 0.6f))
                is JobState.Running -> {
                    val preparing = s.progress == 0f && s.fps == 0f
                    val spec = job.spec()
                    ProgressBlock(
                        stage = when {
                            s.paused -> tr("Paused: phone too hot", "Pause: Handy zu heiß")
                            job.effects.stabilize && s.fps == 0f && s.progress > 0f && s.progress < 0.4f -> tr("Analysing motion…", "Untersucht die Bewegung …")
                            preparing -> tr("Preparing audio…", "Bereitet den Ton vor …")
                            else -> tr("Converting", "Wird umgewandelt")
                        },
                        progress = if (preparing) null else s.progress,
                        detail = listOfNotNull(
                            if (s.fps > 0f) String.format(java.util.Locale.ROOT, "%.1f fps", s.fps) else null,
                            spec?.let { "→ ${it.label}" },
                        ).joinToString(" · ").ifEmpty { null },
                        eta = s.etaSec?.let { tr("${formatDuration(it.toDouble())} left", "noch ${formatDuration(it.toDouble())}") },
                    )
                }
                JobState.Saving -> ProgressBlock(tr("Saving to gallery…", "Speichert in die Galerie …"), null, null, null)
                is JobState.Done -> Text(tr("Done · ${formatBytes(s.sizeBytes)} · took ${formatDuration(s.tookSec.toDouble())}", "Fertig · ${formatBytes(s.sizeBytes)} · Dauer ${formatDuration(s.tookSec.toDouble())}") +
                    " · Movies/Transcodr" + (s.check?.let { "\n$it" } ?: "") +
                    (if (job.originalTrashed) "\n" + tr("Original moved to the bin", "Original liegt im Papierkorb") else ""), color = Teal, fontSize = 13.sp)
                is JobState.Failed -> Text(tr("Failed: ${s.message}", "Fehlgeschlagen: ${s.message}"), color = Amber, fontSize = 12.sp)
                JobState.Cancelled -> Text(tr("Cancelled", "Abgebrochen"), color = Ink.copy(alpha = 0.6f))
                JobState.Ready -> {}
            }
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                when (val s = job.state) {
                    JobState.Ready, JobState.Cancelled, is JobState.Failed ->
                        if (job.info != null) Button(onClick = { onConvert(job.id) }) {
                            Text(if (job.state == JobState.Ready) tr("Convert", "Umwandeln") else tr("Retry", "Nochmal"))
                        }.also {
                            if (job.info != null) {
                                TextButton(onClick = { trimming = !trimming }) { Text(if (trimming) tr("Close trim", "Kürzen schließen") else tr("Trim", "Kürzen")) }
                                TextButton(onClick = { options = !options }) { Text(if (options) tr("Close options", "Optionen schließen") else tr("Options", "Optionen")) }
                            }
                        }
                    JobState.Queued, is JobState.Running -> OutlinedButton(onClick = { onCancel(job) }) { Text(tr("Cancel", "Abbrechen")) }
                    is JobState.Done -> {
                        Button(onClick = { onShare(s.output) }) { Text(tr("Share", "Teilen")) }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = { onOpen(s.output) }) { Text(tr("Play", "Abspielen")) }
                        if (offerTrash && !job.originalTrashed) {
                            TextButton(onClick = { onTrash(job) }) { Text(tr("Original → bin", "Original → Papierkorb")) }
                        }
                    }
                    else -> {}
                }
                Spacer(Modifier.width(4.dp))
                if (job.state is JobState.Failed) {
                    TextButton(onClick = onCopyLog) { Text(tr("Copy log", "Protokoll kopieren")) }
                }
                if (job.state !is JobState.Running && job.state != JobState.Queued && job.state != JobState.Saving) {
                    TextButton(onClick = { onRemove(job.id) }) { Text(tr("Remove", "Entfernen")) }
                }
            }
        }
    }
}

@Composable
internal fun <T> ChipRow(items: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        items.forEach { item ->
            val on = item == selected
            Text(
                label(item),
                color = if (on) Navy else Ink.copy(alpha = 0.85f),
                fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (on) Teal else NavyCard)
                    .clickable { onSelect(item) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}
