package ru.rainedev.sirinmusic.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import ru.rainedev.sirinmusic.BuildConfig

internal fun isSnowSeason(today: LocalDate): Boolean =
    (today.monthValue == 12 && today.dayOfMonth >= 15) ||
        (today.monthValue == 1 && today.dayOfMonth <= 15)

private data class Snowflake(
    val x: Float,
    val phase: Float,
    val speed: Int,
    val swayPhase: Float,
    val swayCycles: Int,
    val swayDp: Float,
    val radiusDp: Float,
    val alpha: Float,
)

@Composable
internal fun SnowfallBackground(modifier: Modifier = Modifier.fillMaxSize(), flakeCount: Int = 60) {
    val today by produceState(initialValue = LocalDate.now()) {
        while (true) {
            val now = ZonedDateTime.now()
            val nextDay = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            delay(java.time.Duration.between(now, nextDay).toMillis().coerceAtLeast(1_000))
            value = LocalDate.now()
        }
    }
    val previewInDev = BuildConfig.DEBUG && BuildConfig.APPLICATION_ID.endsWith(".dev")
    if (!previewInDev && !isSnowSeason(today)) return
    val snowColor = MaterialTheme.colorScheme.onBackground
    val density = LocalDensity.current.density
    val transition = rememberInfiniteTransition(label = "about snow")
    val progress by transition.animateFloat(0f, 1f,
        infiniteRepeatable(tween(60_000, easing = LinearEasing), RepeatMode.Restart), label = "fall")
    val flakes = remember(flakeCount) {
        val random = Random(0x51A1)
        List(flakeCount) {
            Snowflake(
                x = random.nextFloat(),
                phase = random.nextFloat(),
                speed = random.nextInt(2, 6),
                swayPhase = random.nextFloat(),
                swayCycles = random.nextInt(1, 4),
                swayDp = 6f + random.nextFloat() * 14f,
                radiusDp = 1.1f + random.nextFloat() * 0.9f,
                alpha = 0.22f + random.nextFloat() * 0.10f,
            )
        }
    }
    Canvas(modifier) {
        flakes.forEach { flake ->
            val y = ((flake.phase + progress * flake.speed) % 1f) * size.height
            val sway = sin((progress * flake.swayCycles + flake.swayPhase) * (2f * PI).toFloat()) *
                flake.swayDp * density
            drawCircle(snowColor, radius = flake.radiusDp * density,
                center = Offset(flake.x * size.width + sway, y), alpha = flake.alpha)
        }
    }
}
