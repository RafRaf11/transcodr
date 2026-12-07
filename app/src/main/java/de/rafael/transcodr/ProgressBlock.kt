package de.rafael.transcodr

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Track = Color(0xFF0B1626)
private val TealDeep = Color(0xFF2A9D93)
private val Teal = Color(0xFF4FD1C5)
private val TealLight = Color(0xFFA8F0E8)

/**
 * Nightline-style progress: big percentage and time left on one line, a thick
 * rounded bar with a teal gradient and a soft moving sheen, details below.
 * [progress] null = indeterminate (preparing audio, saving).
 */
@Composable
fun ProgressBlock(stage: String, progress: Float?, detail: String?, eta: String?) {
    val animated by animateFloatAsState(progress ?: 0f, tween(600), label = "progress")
    val sheen by rememberInfiniteTransition(label = "sheen").animateFloat(
        initialValue = -0.3f, targetValue = 1.3f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
        label = "sheen",
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (progress != null) "${(progress * 100).toInt()} %" else stage,
                color = Color.White, fontSize = if (progress != null) 28.sp else 18.sp,
                fontWeight = FontWeight.Bold,
            )
            if (progress != null) Text("  $stage", color = Teal, fontSize = 14.sp,
                modifier = Modifier.weight(1f).padding(bottom = 4.dp))
            else Spacer(Modifier.weight(1f))
            eta?.let { Text(it, color = Color.White.copy(alpha = 0.75f), fontSize = 14.sp,
                modifier = Modifier.padding(bottom = 4.dp)) }
        }
        Canvas(Modifier.fillMaxWidth().height(12.dp)) {
            val r = CornerRadius(size.height / 2)
            drawRoundRect(Track, cornerRadius = r)
            val fillW = if (progress == null) size.width else size.width * animated.coerceIn(0f, 1f)
            if (fillW > 0f) {
                val fill = if (progress == null) Brush.horizontalGradient(listOf(TealDeep.copy(alpha = 0.5f), TealDeep.copy(alpha = 0.5f)))
                else Brush.horizontalGradient(listOf(TealDeep, Teal), endX = size.width)
                drawRoundRect(fill, size = Size(fillW, size.height), cornerRadius = r)
                // Moving sheen, clipped to the filled part.
                val x = sheen * size.width
                val w = size.width * 0.18f
                val left = (x - w).coerceAtLeast(0f)
                val right = (x + w).coerceAtMost(fillW)
                if (right > left) drawRoundRect(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, TealLight.copy(alpha = 0.45f), Color.Transparent),
                        startX = x - w, endX = x + w,
                    ),
                    topLeft = Offset(left, 0f), size = Size(right - left, size.height), cornerRadius = r,
                )
            }
        }
        detail?.let { Text(it, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp) }
    }
}
