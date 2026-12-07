package de.rafael.transcodr

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Navy = Color(0xFF0B1626)
private val NavyCard = Color(0xFF1B3358)
private val Teal = Color(0xFF4FD1C5)

/** App settings, stored in the "ui" SharedPreferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    var technicalNames: Boolean
        get() = prefs.getBoolean("technical_names", true)
        set(v) = prefs.edit().putBoolean("technical_names", v).apply()
}

fun Preset.chipLabel(technical: Boolean) = if (technical) this.technical else short

@Composable
fun SettingsScreen(technicalNames: Boolean, onTechnicalNames: (Boolean) -> Unit, version: String, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    Column(
        Modifier.fillMaxSize().background(Navy).safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onClose) { Text("‹ Back") }
            Text("Settings", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = NavyCard),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Technical preset names", color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Show the encoding of the output file (" +
                            Preset.entries.joinToString(", ") { it.technical } +
                            ") instead of " + Preset.entries.joinToString(", ") { it.short } + ".",
                        color = Color.White.copy(alpha = 0.65f), fontSize = 13.sp,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = technicalNames, onCheckedChange = onTechnicalNames,
                    colors = SwitchDefaults.colors(checkedTrackColor = Teal, checkedThumbColor = Navy),
                )
            }
        }
        Text("Transcodr $version", color = Color.White.copy(alpha = 0.4f), fontSize = 12.sp)
    }
}
