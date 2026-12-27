package de.rafael.transcodr

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue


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
    /** Ask about 4× slow motion when a 100 or 120 fps clip is added. */
    var askSlowMo: Boolean
        get() = prefs.getBoolean("ask_slow_mo", true)
        set(v) = prefs.edit().putBoolean("ask_slow_mo", v).apply()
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
    onClose: () -> Unit,
) {
    var charging by remember { mutableStateOf(settings.autoOnlyCharging) }
    var trash by remember { mutableStateOf(settings.offerTrash) }
    var askSlowMo by remember { mutableStateOf(settings.askSlowMo) }
    SettingsPage("Transcodr", onClose) {
        SettingsGroup(tr("Automation", "Automatik")) {
            SwitchRow(
            tr("Convert new clips automatically", "Neue Clips automatisch umwandeln"),
            tr("When new videos appear (e.g. from the Creators' App) that the phone can't play, convert them " +
                "in the background with the preset currently selected on the main screen. Needs access to videos " +
                "and, to start without opening the app, unrestricted battery use.",
                "Neue Videos (z. B. aus der Creators' App), die das Handy nicht abspielen kann, im Hintergrund " +
                "mit der auf der Startseite gewählten Vorgabe umwandeln. Braucht Zugriff auf Videos und, um ohne " +
                "Öffnen der App zu starten, uneingeschränkte Akkunutzung."),
            autoMode, change = onAutoMode,
        )
            SwitchRow(
            tr("…only while charging", "… nur beim Laden"),
            tr("Wait for the charger before converting automatically.", "Mit dem automatischen Umwandeln auf das Ladegerät warten."),
            charging, enabled = autoMode, { charging = it; settings.autoOnlyCharging = it },
        )
            SwitchRow(
            tr("Offer to move originals to the bin", "Originale in den Papierkorb anbieten"),
            tr("After a conversion, the card gets a button to move the camera original to the bin " +
                "(recoverable for 30 days). A 4:2:2 original is 3–5× larger than the converted file.",
                "Nach dem Umwandeln erscheint eine Taste, die das Original der Kamera in den Papierkorb legt " +
                "(30 Tage lang wiederherstellbar). Ein 4:2:2-Original ist 3–5× so groß wie die fertige Datei."),
            trash, change = { trash = it; settings.offerTrash = it },
        )
        }
        SettingsGroup(tr("Slow motion", "Zeitlupe")) {
            SwitchRow(
            tr("Ask for 100 and 120 fps clips", "Bei Clips mit 100 und 120 fps fragen"),
            tr("When you add such a clip, ask whether to make it 4× slower (25 or 30 fps). Clips converted " +
                "automatically keep their speed. Slow motion is always in a clip's options too.",
                "Beim Hinzufügen fragen, ob der Clip 4× langsamer werden soll (25 oder 30 fps). Automatisch " +
                "umgewandelte Clips behalten ihr Tempo. Zeitlupe gibt es auch immer in den Optionen eines Clips."),
            askSlowMo, change = { askSlowMo = it; settings.askSlowMo = it },
        )
        }
        SettingsGroup(tr("Presets", "Vorgaben")) {
            SwitchRow(
            tr("Choose codec and resolution separately", "Codec und Auflösung getrennt wählen"),
            tr("Instead of the four presets, pick a codec (", "Statt der vier Vorgaben einen Codec (") + Codec.entries.joinToString(", ") { it.label } +
                tr(") and a resolution (", ") und eine Auflösung (") + Resolution.entries.joinToString(", ") { it.label } +
                tr("). Bitrate follows from both and the frame rate. The WhatsApp size limits only apply to the presets.",
                    ") wählen. Die Bitrate ergibt sich daraus und aus der Bildrate. Die Größengrenzen von WhatsApp gelten nur für die Vorgaben."),
            separateChoice, change = onSeparateChoice,
        )
            SwitchRow(
            tr("Technical preset names", "Technische Namen der Vorgaben"),
            tr("Show the encoding of the output file (", "Das Format der fertigen Datei anzeigen (") +
                Preset.entries.joinToString(", ") { it.technical } +
                tr(") instead of ", ") statt ") + Preset.entries.joinToString(", ") { it.short } + ".",
            technicalNames, enabled = !separateChoice, onTechnicalNames,
        )
        }
    }
}
