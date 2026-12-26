package de.rafael.transcodr

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File


/** Preview frames come from FFmpeg: the phone's own decoder can't open 4:2:2 clips. */
object Frames {
    fun grab(context: Context, uri: Uri, atSec: Double): ImageBitmap? {
        val out = File(context.cacheDir, "frame_${uri.hashCode()}_${(atSec * 10).toLong()}.jpg")
        if (!out.exists()) {
            val input = FFmpegKitConfig.getSafParameterForRead(context, uri)
            val s = FFmpegKit.executeWithArguments(Presets.frameArgs(input, atSec, out.path).toTypedArray())
            if (!ReturnCode.isSuccess(s.returnCode)) return null
        }
        return BitmapFactory.decodeFile(out.path)?.asImageBitmap()
    }

    /**
     * Full-resolution still at [atSec] into Pictures/Transcodr, dated to that moment
     * of the recording. Returns the file name, or null on failure.
     */
    fun savePhoto(context: Context, job: Job, atSec: Double): String? {
        val info = job.info ?: return null
        val tmp = File(context.cacheDir, "photo_${job.id}.jpg")
        val input = FFmpegKitConfig.getSafParameterForRead(context, job.uri)
        val s = FFmpegKit.executeWithArguments(Presets.photoArgs(input, atSec, tmp.path).toTypedArray())
        if (!ReturnCode.isSuccess(s.returnCode) || !tmp.exists()) return null
        val name = job.name.substringBeforeLast('.') + "_" + formatTime(atSec).replace(':', '-') + ".jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Transcodr")
            info.creationTime?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }
                ?.let { put(MediaStore.Images.Media.DATE_TAKEN, it + (atSec * 1000).toLong()) }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)!!.use { out -> tmp.inputStream().use { it.copyTo(out) } }
        tmp.delete()
        return name
    }
}

/** "1:05.3" */
fun formatTime(sec: Double): String {
    val tenths = Math.round(sec * 10)
    val s = tenths / 10
    return if (s >= 3600) "%d:%02d:%02d.%d".format(s / 3600, s / 60 % 60, s % 60, tenths % 10)
    else "%d:%02d.%d".format(s / 60, s % 60, tenths % 10)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrimEditor(job: Job, onTrim: (ClosedFloatingPointRange<Double>?) -> Unit, onClose: () -> Unit) {
    val info = job.info ?: return
    val dur = info.durationSec.toFloat()
    var range by remember(job.id) {
        mutableStateOf(job.trim?.let { it.start.toFloat()..it.endInclusive.toFloat() } ?: 0f..dur)
    }
    // Committed values drive the preview frames (not every slider pixel).
    var committed by remember(job.id) { mutableStateOf(range) }
    fun commit(r: ClosedFloatingPointRange<Float>) {
        val s = r.start.coerceIn(0f, dur); val e = r.endInclusive.coerceIn(s + 0.5f, dur)
        range = s..e; committed = s..e
        onTrim(if (s < 0.05f && e > dur - 0.05f) null else s.toDouble()..e.toDouble())
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Navy).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Text(tr("Start ${formatTime(range.start.toDouble())}", "Anfang ${formatTime(range.start.toDouble())}"), color = Ink, fontSize = 14.sp)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(formatTime((range.endInclusive - range.start).toDouble()), color = Teal, fontSize = 14.sp)
            }
            Text(tr("End ${formatTime(range.endInclusive.toDouble())}", "Ende ${formatTime(range.endInclusive.toDouble())}"), color = Ink, fontSize = 14.sp)
        }
        RangeSlider(
            value = range,
            onValueChange = { range = it },
            onValueChangeFinished = { commit(range) },
            valueRange = 0f..dur,
            colors = SliderDefaults.colors(thumbColor = Amber, activeTrackColor = Teal),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Nudge("−1s") { commit((range.start - 1f)..range.endInclusive) }
            Nudge("+1s") { commit((range.start + 1f)..range.endInclusive) }
            Box(Modifier.weight(1f))
            Nudge("−1s") { commit(range.start..(range.endInclusive - 1f)) }
            Nudge("+1s") { commit(range.start..(range.endInclusive + 1f)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Preview(job.uri, committed.start.toDouble(), info, Modifier.weight(1f))
            // The last frame sits a little before the end time.
            Preview(job.uri, maxOf(0.0, committed.endInclusive - 0.1), info, Modifier.weight(1f))
        }
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var saving by remember { mutableStateOf(false) }
        fun photo(at: Double) {
            if (saving) return
            saving = true
            scope.launch {
                val name = withContext(Dispatchers.IO) { runCatching { Frames.savePhoto(context, job, at) }.getOrNull() }
                saving = false
                Toast.makeText(context, name?.let { tr("Saved Pictures/Transcodr/$it", "Gespeichert: Pictures/Transcodr/$it") } ?: tr("Couldn't save the photo", "Das Foto ließ sich nicht speichern"), Toast.LENGTH_SHORT).show()
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { photo(committed.start.toDouble()) }, modifier = Modifier.weight(1f)) {
                Text(if (saving) tr("Saving…", "Speichert …") else tr("📷 Start frame", "📷 Erstes Bild"), fontSize = 13.sp)
            }
            OutlinedButton(onClick = { photo(maxOf(0.0, committed.endInclusive - 0.1)) }, modifier = Modifier.weight(1f)) {
                Text(if (saving) tr("Saving…", "Speichert …") else tr("📷 End frame", "📷 Letztes Bild"), fontSize = 13.sp)
            }
        }
        Row {
            TextButton(onClick = { commit(0f..dur) }) { Text(tr("Reset", "Zurücksetzen")) }
            Box(Modifier.weight(1f))
            TextButton(onClick = onClose) { Text(tr("Done", "Fertig")) }
        }
    }
}

@Composable
private fun Nudge(label: String, onClick: () -> Unit) =
    OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 10.dp)) {
        Text(label, fontSize = 13.sp)
    }

@Composable
private fun Preview(uri: Uri, atSec: Double, info: ClipInfo, modifier: Modifier) {
    val context = LocalContext.current
    var bmp by remember { mutableStateOf<ImageBitmap?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(uri, (atSec * 10).toLong()) {
        loading = true
        bmp = withContext(Dispatchers.IO) { runCatching { Frames.grab(context, uri, atSec) }.getOrNull() }
        loading = false
    }
    val portrait = info.rotation == 90 || info.rotation == 270
    val ratio = if (portrait) info.height.toFloat() / info.width else info.width.toFloat() / info.height
    Box(
        modifier.aspectRatio(ratio.coerceIn(0.4f, 2.5f)).heightIn(max = 160.dp)
            .clip(RoundedCornerShape(8.dp)).background(NavyCard),
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        if (loading) Text("…", color = Ink.copy(alpha = 0.7f), fontSize = 18.sp)
        else if (bmp == null) Text(tr("no preview", "keine Vorschau"), color = Ink.copy(alpha = 0.5f), fontSize = 12.sp)
    }
}
