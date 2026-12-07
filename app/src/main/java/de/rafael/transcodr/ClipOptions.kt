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

private val Navy = Color(0xFF0B1626)
private val NavyCard = Color(0xFF1B3358)
private val Teal = Color(0xFF4FD1C5)
private val Amber = Color(0xFFFFC542)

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
        Label("Colours")
        Pills(ColorFix.entries, fx.color, { it.label }) { c -> set { it.copy(color = c) } }
        Hint(when (fx.color) {
            ColorFix.NONE -> if (info.isHlg) "This clip is HLG. 10-bit H.265 keeps it as HDR; 8-bit outputs convert it to normal colours anyway."
                else "Keeps the colours as recorded."
            ColorFix.SLOG3 -> "For clips shot with an S-Log3 picture profile (flat, grey look). Sony doesn't mark these in the file."
            ColorFix.HLG -> "Turns HLG (HDR) into normal SDR colours that look the same on every screen."
        })

        Label("Stabilise")
        Pills(listOf(false, true), fx.stabilize, { if (it) "On" else "Off" }) { v -> set { it.copy(stabilize = v) } }
        if (fx.stabilize) Hint("Analyses the motion first, so the conversion takes about twice as long. Zooms in slightly.")

        if (Effects.canCrop(info)) {
            Label("Crop to 9:16 (Reels, Status)")
            Pills(listOf(false, true), fx.crop916 != null, { if (it) "On" else "Off" }) { v ->
                set { it.copy(crop916 = if (v) 0.5f else null) }
            }
            fx.crop916?.let { pos ->
                var p by remember(job.id) { mutableFloatStateOf(pos) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Left", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                    Slider(
                        value = p, onValueChange = { p = it }, onValueChangeFinished = { set { it.copy(crop916 = p) } },
                        colors = SliderDefaults.colors(thumbColor = Amber, activeTrackColor = Teal),
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    Text("Right", color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)
                }
                Hint("Position of the ${Effects.cropWidth(info)}×${info.height} window in the frame.")
            }
        }

        val factors = Effects.slowMoFactors(info.fps)
        if (factors.isNotEmpty()) {
            Label("Slow motion")
            Pills(listOf(1) + factors, fx.slowMo, { f ->
                if (f == 1) "Off" else "$f× (${formatFps(info.fps)} → ${formatFps(Math.round(info.fps / f * 100) / 100.0)} fps)"
            }) { f -> set { it.copy(slowMo = f) } }
            if (fx.slowMo > 1) Hint("Keeps every frame and plays them ${fx.slowMo}× slower. The sound is left out.")
        }

        Row {
            TextButton(onClick = { Jobs.update(job.id) { it.copy(effects = Effects()) } }) { Text("Reset") }
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Done") }
        }
    }
}

@Composable
private fun Label(text: String) = Text(text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Hint(text: String) = Text(text, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp)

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
                color = if (on) Navy else Color.White.copy(alpha = 0.85f),
                fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) Teal else NavyCard)
                    .clickable { onSelect(item) }.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}
