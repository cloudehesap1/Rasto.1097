package com.rasto.assistant.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import com.rasto.assistant.core.AssistantState
import com.rasto.assistant.ui.theme.RastoColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * JARVIS tarzı RASTO çekirdeği: dönen HUD halkaları, ölçek çizgileri, ışıyan merkez ve
 * duruma göre değişen animasyon. Yalnızca Canvas çizimi kullanır (düşük donanımda da akıcı).
 */
@Composable
fun JarvisCore(state: AssistantState, level: Float, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "core")
    val speed = when (state) {
        AssistantState.PROCESSING, AssistantState.STARTING -> 1400
        AssistantState.LISTENING, AssistantState.WAKE_WORD_DETECTED, AssistantState.WAITING_FOR_FOLLOW_UP -> 4000
        AssistantState.SPEAKING -> 3000
        AssistantState.DISABLED, AssistantState.STOPPING -> 24000
        else -> 9000
    }
    val rot by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(speed, easing = LinearEasing)), label = "rot")
    val rotSlow by inf.animateFloat(360f, 0f, infiniteRepeatable(tween(speed * 2, easing = LinearEasing)), label = "rot2")
    val pulse by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart), label = "pulse")
    val phase by inf.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "phase")
    val lvl by animateFloatAsState(level, tween(110), label = "lvl")

    val accent by animateColorAsState(
        when (state) {
            AssistantState.ERROR -> RastoColors.Error
            AssistantState.DISABLED, AssistantState.STOPPING -> Color(0xFF3B4656)
            AssistantState.PROCESSING, AssistantState.STARTING -> RastoColors.Blue
            AssistantState.SPEAKING -> RastoColors.Cyan
            AssistantState.LISTENING, AssistantState.WAKE_WORD_DETECTED, AssistantState.WAITING_FOR_FOLLOW_UP -> RastoColors.Cyan
            else -> RastoColors.CyanDim
        }, tween(400), label = "accent"
    )
    val active = state != AssistantState.DISABLED && state != AssistantState.STOPPING
    val listening = state == AssistantState.LISTENING || state == AssistantState.WAITING_FOR_FOLLOW_UP || state == AssistantState.WAKE_WORD_DETECTED

    Canvas(modifier) {
        val c = Offset(size.width / 2, size.height / 2)
        val R = size.minDimension / 2 * 0.92f
        val boost = if (listening) lvl * 0.08f else 0f

        // dış ışıma
        drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = if (active) 0.22f else 0.06f), Color.Transparent), c, R * 1.05f), R * 1.05f, c)

        // yayılan dalga halkası
        if (active) {
            val pr = R * (0.45f + 0.55f * pulse)
            drawCircle(accent.copy(alpha = (1f - pulse) * 0.35f), pr, c, style = Stroke(1.dp.toPx()))
        }

        // ölçek çizgileri (dış halka)
        rotate(rotSlow, c) { ticks(c, R * 0.98f, 72, accent.copy(alpha = if (active) 0.55f else 0.2f), R * 0.035f) }

        // segmentli yaylar
        rotate(rot, c) {
            arcs(c, R * 0.86f, listOf(0f to 70f, 95f to 40f, 160f to 90f, 275f to 55f), accent.copy(alpha = if (active) 0.9f else 0.3f), 2.5.dp.toPx())
        }
        rotate(-rot * 1.4f, c) {
            arcs(c, R * 0.76f, listOf(20f to 120f, 200f to 110f), accent.copy(alpha = if (active) 0.55f else 0.2f), 1.5.dp.toPx())
        }
        drawCircle(accent.copy(alpha = 0.18f), R * 0.68f, c, style = Stroke(1.dp.toPx()))

        // konuşurken / dinlerken radyal ses dalgası
        val bars = 60
        val inner = R * 0.56f
        for (i in 0 until bars) {
            val a = (i.toFloat() / bars) * 2f * PI.toFloat()
            val amp = when (state) {
                AssistantState.SPEAKING -> 0.25f + 0.75f * abs(sin(phase * 2 + i * 0.45f)) * abs(cos(phase + i * 0.13f))
                AssistantState.LISTENING, AssistantState.WAITING_FOR_FOLLOW_UP, AssistantState.WAKE_WORD_DETECTED ->
                    0.1f + lvl * (0.6f + 0.4f * abs(sin(phase + i * 0.7f)))
                AssistantState.PROCESSING -> 0.15f + 0.2f * abs(sin(phase * 3 + i * 0.3f))
                AssistantState.STANDBY -> 0.06f + lvl * 0.4f
                else -> 0.03f
            }
            val len = R * 0.13f * amp
            val s = Offset(c.x + cos(a) * inner, c.y + sin(a) * inner)
            val e = Offset(c.x + cos(a) * (inner + len), c.y + sin(a) * (inner + len))
            drawLine(accent.copy(alpha = if (active) 0.85f else 0.25f), s, e, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        }

        // çekirdek
        val coreR = R * (0.42f + boost)
        drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = if (active) 0.75f else 0.25f), accent.copy(alpha = 0.12f), Color(0xFF05080C)), c, coreR), coreR, c)
        drawCircle(accent.copy(alpha = if (active) 0.9f else 0.3f), coreR, c, style = Stroke(1.5.dp.toPx()))
        drawCircle(Color.White.copy(alpha = if (active) 0.85f else 0.25f), coreR * 0.16f, c)
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = if (active) 0.35f else 0.08f), Color.Transparent), c, coreR * 0.55f), coreR * 0.55f, c)

        // düşünürken iç dönen yay
        if (state == AssistantState.PROCESSING || state == AssistantState.STARTING) {
            rotate(rot * 2, c) { arcs(c, coreR * 0.78f, listOf(0f to 80f, 180f to 80f), Color.White.copy(alpha = 0.8f), 2.dp.toPx()) }
        }
    }
}

private fun DrawScope.ticks(c: Offset, r: Float, n: Int, color: Color, len: Float) {
    for (i in 0 until n) {
        val a = (i.toFloat() / n) * 2f * PI.toFloat()
        val l = if (i % 6 == 0) len * 1.8f else len
        drawLine(color, Offset(c.x + cos(a) * (r - l), c.y + sin(a) * (r - l)), Offset(c.x + cos(a) * r, c.y + sin(a) * r), strokeWidth = if (i % 6 == 0) 2f else 1f)
    }
}

private fun DrawScope.arcs(c: Offset, r: Float, segs: List<Pair<Float, Float>>, color: Color, w: Float) {
    for ((start, sweep) in segs) {
        drawArc(color, start, sweep, false, Offset(c.x - r, c.y - r), Size(r * 2, r * 2), style = Stroke(w, cap = StrokeCap.Round))
    }
}
