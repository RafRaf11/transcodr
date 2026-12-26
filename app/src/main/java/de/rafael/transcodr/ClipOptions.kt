package de.rafael.transcodr

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp


/** Colours, stabilisation, 9:16 crop and slow motion for one clip. */
@Composable
fun ClipOptions(job: Job, onClose: () -> Unit) {
    val info = job.info ?: return
    val fx = job.effects
    fun set(f: (Effects) -> Effects) = Jobs.update(job.id) { it.copy(effects = f(it.effects)) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Navy).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Label(tr("Colours", "Farben"))
        Pills(ColorFix.entries, fx.color, { it.label }) { c -> set { it.copy(color = c) } }
        Hint(when (fx.color) {
            ColorFix.NONE -> if (info.isHlg) tr("This clip is HLG. 10-bit H.265 keeps it as HDR; 8-bit outputs convert it to normal colours anyway.", "Dieser Clip ist HLG. H.265 mit 10 Bit behält ihn als HDR, 8-Bit-Ausgaben wandeln ihn ohnehin in normale Farben um.")
                else tr("Keeps the colours as recorded.", "Behält die Farben wie aufgenommen.")
            ColorFix.SLOG3 -> tr("For clips shot with an S-Log3 picture profile (flat, grey look). Sony doesn't mark these in the file.", "Für Clips mit dem Fotoprofil S-Log3 (flaches, graues Bild). Sony vermerkt das nicht in der Datei.")
            ColorFix.HLG -> tr("Turns HLG (HDR) into normal SDR colours that look the same on every screen.", "Wandelt HLG (HDR) in normale SDR-Farben um, die auf jedem Bildschirm gleich aussehen.")
        })

        Label(tr("Stabilise", "Stabilisieren"))
        Pills(listOf(false, true), fx.stabilize, { if (it) tr("On", "An") else tr("Off", "Aus") }) { v -> set { it.copy(stabilize = v) } }
        if (fx.stabilize) Hint(tr("Analyses the motion first, so the conversion takes about twice as long. Zooms in slightly.", "Untersucht zuerst die Bewegung, die Umwandlung dauert daher etwa doppelt so lange. Zoomt leicht hinein."))

        if (Effects.canCrop(info)) {
            Label(tr("Crop to 9:16 (Reels, Status)", "Auf 9:16 zuschneiden (Reels, Status)"))
            Pills(listOf(false, true), fx.crop916 != null, { if (it) tr("On", "An") else tr("Off", "Aus") }) { v ->
                set { it.copy(crop916 = if (v) 0.5f else null) }
            }
            fx.crop916?.let { pos ->
                var p by remember(job.id) { mutableFloatStateOf(pos) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Left", "Links"), color = Ink.copy(alpha = 0.6f), fontSize = 12.sp)
                    Slider(
                        value = p, onValueChange = { p = it }, onValueChangeFinished = { set { it.copy(crop916 = p) } },
                        colors = SliderDefaults.colors(thumbColor = Amber, activeTrackColor = Teal),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    Text(tr("Right", "Rechts"), color = Ink.copy(alpha = 0.6f), fontSize = 12.sp)
                }
                Hint(tr("Position of the ${Effects.cropWidth(info)}×${info.height} window in the frame.", "Lage des Ausschnitts (${Effects.cropWidth(info)}×${info.height}) im Bild."))
            }
        }

        val factors = Effects.slowMoFactors(info.fps)
        if (factors.isNotEmpty()) {
            Label(tr("Slow motion", "Zeitlupe"))
            Pills(listOf(1) + factors, fx.slowMo, { f ->
                if (f == 1) tr("Off", "Aus") else "$f× (${formatFps(info.fps)} → ${formatFps(Math.round(info.fps / f * 100) / 100.0)} fps)"
            }) { f -> set { it.copy(slowMo = f) } }
            if (fx.slowMo > 1) Hint(tr("Keeps every frame and plays them ${fx.slowMo}× slower. The sound is left out.", "Behält jedes Bild und spielt alles ${fx.slowMo}× langsamer ab. Der Ton entfällt."))
        }

        Row {
            TextButton(onClick = { Jobs.update(job.id) { it.copy(effects = Effects()) } }) { Text(tr("Reset", "Zurücksetzen")) }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            TextButton(onClick = onClose) { Text(tr("Done", "Fertig")) }
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Hint(text: String) = Text(text, color = Ink.copy(alpha = 0.6f), fontSize = 12.sp)

@Composable
private fun <T> Pills(items: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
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
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) Teal else NavyCard)
                    .clickable { onSelect(item) }.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}
