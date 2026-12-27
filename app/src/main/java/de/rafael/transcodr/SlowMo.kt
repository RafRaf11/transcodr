package de.rafael.transcodr

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** "4× slow motion?" for the first of the [waiting] clips, on request for all of them. */
@Composable
fun SlowMoQuestion(waiting: List<Job>) {
    val job = waiting.firstOrNull() ?: return
    val info = job.info ?: return
    val f = Effects.ASK_FACTOR
    val others = waiting.size - 1
    var all by remember { mutableStateOf(false) }
    fun answer(slow: Boolean) = Jobs.answerSlowMo((if (all) waiting else listOf(job)).map { it.id }, slow)
    fun rate(fps: Double) = formatFps(Math.round(fps * 100) / 100.0)
    AlertDialog(
        onDismissRequest = { answer(false) },
        containerColor = NavyCard,
        title = { Text(tr("Convert to slow motion?", "In Zeitlupe umwandeln?"), color = Ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("${job.name} was recorded at ${rate(info.fps)} fps.", "${job.name} wurde mit ${rate(info.fps)} fps aufgenommen."), color = Ink, fontSize = 14.sp)
                Text(tr("$f× slower it plays at ${rate(info.fps / f)} fps and lasts ${formatDuration(info.durationSec * f)} instead of ${formatDuration(info.durationSec)}. The sound is left out.",
                    "$f× langsamer läuft er mit ${rate(info.fps / f)} fps und dauert ${formatDuration(info.durationSec * f)} statt ${formatDuration(info.durationSec)}. Der Ton entfällt."),
                    color = Ink.copy(alpha = 0.75f), fontSize = 14.sp)
                if (others > 0) Row(Modifier.fillMaxWidth().clickable { all = !all }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(all, { all = it })
                    Text(if (others == 1) tr("Same for the other clip", "Auch für den anderen Clip") else tr("Same for the other $others clips", "Auch für die anderen $others Clips"),
                        color = Ink, fontSize = 14.sp)
                }
            }
        },
        confirmButton = { Button(onClick = { answer(true) }) { Text(tr("$f× slower", "$f× langsamer")) } },
        dismissButton = { TextButton(onClick = { answer(false) }) { Text(tr("Normal speed", "Normales Tempo")) } },
    )
}
