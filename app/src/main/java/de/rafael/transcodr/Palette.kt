package de.rafael.transcodr

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * Nightline colours for dark and light. [dark] follows [Look] and is set at the top of the screen. Teal and amber get
 * darker in light mode so text in them stays readable on a light background.
 */
object Palette { var dark by androidx.compose.runtime.mutableStateOf(true) }

private fun pick(dark: Long, light: Long) = Color(if (Palette.dark) dark else light)

internal val Navy get() = pick(0xFF0B1626, 0xFFF2F5F9)      // background
internal val NavyCard get() = pick(0xFF14233A, 0xFFFFFFFF)  // cards
internal val Teal get() = pick(0xFF4FD1C5, 0xFF0F7F74)
internal val TealDeep get() = pick(0xFF2A9D93, 0xFF0E7A70)
internal val TealLight get() = pick(0xFFA8F0E8, 0xFF7FD8CE)
internal val Amber get() = pick(0xFFFFC542, 0xFF8A5F00)
internal val Track get() = pick(0xFF0B1626, 0xFFD9E1EC)     // progress track
internal val Ink get() = pick(0xFFE6EDF5, 0xFF0B1626)       // text
