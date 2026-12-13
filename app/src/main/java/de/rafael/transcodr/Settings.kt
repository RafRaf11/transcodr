package de.rafael.transcodr

import android.app.UiModeManager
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp


/** App settings, stored in the "ui" SharedPreferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    var technicalNames: Boolean
        get() = prefs.getBoolean("technical_names", true)
        set(v) = prefs.edit().putBoolean("technical_names", v).apply()
    var separateChoice: Boolean
        get() = prefs.getBoolean("separate_choice", false)
        set(v) = prefs.edit().putBoolean("separate_choice", v).apply()
    var autoMode: Boolean
        get() = prefs.getBoolean("auto_mode", false)
        set(v) = prefs.edit().putBoolean("auto_mode", v).apply()
    var autoOnlyCharging: Boolean
        get() = prefs.getBoolean("auto_charging", true)
        set(v) = prefs.edit().putBoolean("auto_charging", v).apply()
    /** MediaStore DATE_ADDED (seconds) up to which auto mode has looked. */
    var autoLastScan: Long
        get() = prefs.getLong("auto_last_scan", 0)
        set(v) = prefs.edit().putLong("auto_last_scan", v).apply()
    var offerTrash: Boolean
        get() = prefs.getBoolean("offer_trash", true)
        set(v) = prefs.edit().putBoolean("offer_trash", v).apply()
    /** The main screen's current choice, which auto mode uses too. */
    var preset: Preset
        get() = runCatching { Preset.valueOf(prefs.getString("preset", "")!!) }.getOrDefault(Preset.PHONE)
        set(v) = prefs.edit().putString("preset", v.name).apply()
    var custom: Custom
        get() = Custom(
            runCatching { Codec.valueOf(prefs.getString("codec", "")!!) }.getOrDefault(Codec.HEVC10),
            runCatching { Resolution.valueOf(prefs.getString("resolution", "")!!) }.getOrDefault(Resolution.ORIGINAL),
        )
        set(v) = prefs.edit().putString("codec", v.codec.name).putString("resolution", v.resolution.name).apply()
}

fun Preset.chipLabel(technical: Boolean) = if (technical) this.technical else short

@Composable
fun SettingsScreen(
    settings: Settings,
    technicalNames: Boolean, onTechnicalNames: (Boolean) -> Unit,
    separateChoice: Boolean, onSeparateChoice: (Boolean) -> Unit,
    autoMode: Boolean, onAutoMode: (Boolean) -> Unit,
    version: String, onClose: () -> Unit,
) {
    var charging by remember { mutableStateOf(settings.autoOnlyCharging) }
    var trash by remember { mutableStateOf(settings.offerTrash) }
    BackHandler(onBack = onClose)
    Column(
        Modifier.fillMaxSize().background(Navy).safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onClose) { Text("‹ Back") }
            Text("Settings", color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        Section("Appearance")
        ThemeCard()
        Section("Automation")
        Toggle(
            "Convert new clips automatically",
            "When new videos appear (e.g. from the Creators' App) that the phone can't play, convert them " +
                "in the background with the preset currently selected on the main screen. Needs access to videos " +
                "and, to start without opening the app, unrestricted battery use.",
            autoMode, onAutoMode,
        )
        Toggle(
            "…only while charging",
            "Wait for the charger before converting automatically.",
            charging, { charging = it; settings.autoOnlyCharging = it }, enabled = autoMode,
        )
        Toggle(
            "Offer to move originals to the bin",
            "After a conversion, the card gets a button to move the camera original to the bin " +
                "(recoverable for 30 days). A 4:2:2 original is 3–5× larger than the converted file.",
            trash, { trash = it; settings.offerTrash = it },
        )
        Section("Presets")
        Toggle(
            "Choose codec and resolution separately",
            "Instead of the four presets, pick a codec (" + Codec.entries.joinToString(", ") { it.label } +
                ") and a resolution (" + Resolution.entries.joinToString(", ") { it.label } +
                "). Bitrate follows from both and the frame rate. The WhatsApp size limits only apply to the presets.",
            separateChoice, onSeparateChoice,
        )
        Toggle(
            "Technical preset names",
            "Show the encoding of the output file (" +
                Preset.entries.joinToString(", ") { it.technical } +
                ") instead of " + Preset.entries.joinToString(", ") { it.short } + ".",
            technicalNames, onTechnicalNames, enabled = !separateChoice,
        )
        Text("Transcodr $version", color = Ink.copy(alpha = 0.4f), fontSize = 12.sp)
    }
}

@Composable
private fun Toggle(title: String, text: String, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val alpha = if (enabled) 1f else 0.45f
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = NavyCard),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, color = Ink.copy(alpha = alpha), fontWeight = FontWeight.SemiBold)
                Text(text, color = Ink.copy(alpha = 0.65f * alpha), fontSize = 13.sp)
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = checked, onCheckedChange = onChange, enabled = enabled,
                colors = SwitchDefaults.colors(checkedTrackColor = Teal, checkedThumbColor = Navy),
            )
        }
    }
}

/** Light / dark / like the phone. Android keeps the choice per app (setApplicationNightMode) and
 *  restarts the activity in it; the prefs copy is only for showing the current choice. */
@Composable
private fun ThemeCard() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("ui", Context.MODE_PRIVATE) }
    val current = remember { prefs.getInt("theme", UiModeManager.MODE_NIGHT_AUTO) }
    val options = listOf(UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES)
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = NavyCard),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Light or dark", color = Ink, fontWeight = FontWeight.SemiBold)
            ChipRow(options, current, { when (it) { UiModeManager.MODE_NIGHT_NO -> "Light"; UiModeManager.MODE_NIGHT_YES -> "Dark"; else -> "Like the phone" } }) {
                prefs.edit().putInt("theme", it).apply()
                ctx.getSystemService(UiModeManager::class.java).setApplicationNightMode(it)
            }
        }
    }
}

@Composable
private fun Section(title: String) =
    Text(title.uppercase(), color = Teal, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp))
