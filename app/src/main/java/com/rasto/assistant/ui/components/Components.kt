package com.rasto.assistant.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.rasto.assistant.core.AssistantState
import com.rasto.assistant.ui.theme.RastoColors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

fun stateColor(s: AssistantState): Color = when (s) {
    AssistantState.DISABLED, AssistantState.STOPPING -> Color(0xFF3A404C)
    AssistantState.ERROR -> RastoColors.Error
    AssistantState.STANDBY, AssistantState.STARTING -> RastoColors.BlueDim
    AssistantState.WAKE_WORD_DETECTED, AssistantState.LISTENING, AssistantState.WAITING_FOR_FOLLOW_UP -> RastoColors.Blue
    AssistantState.PROCESSING -> RastoColors.BlueSoft
    AssistantState.SPEAKING -> Color(0xFF7FB8FF)
}

/** Ortadaki RASTO ses animasyonu: duruma göre nefes alır, dinlerken mikrofon seviyesine tepki verir. */
@Composable
fun RastoOrb(state: AssistantState, level: Float, modifier: Modifier = Modifier) {
    val inf = rememberInfiniteTransition(label = "orb")
    val breathe by inf.animateFloat(0.94f, 1.03f, infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breathe")
    val rot by inf.animateFloat(0f, 360f, infiniteRepeatable(tween(1800, easing = LinearEasing)), label = "rot")
    val phase by inf.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "phase")
    val lvl by animateFloatAsState(if (state == AssistantState.LISTENING || state == AssistantState.WAITING_FOR_FOLLOW_UP || state == AssistantState.STANDBY) level else 0f, tween(120), label = "lvl")
    val color = stateColor(state)
    val active = state != AssistantState.DISABLED && state != AssistantState.STOPPING

    Canvas(modifier) {
        val c = Offset(size.width / 2, size.height / 2)
        val base = size.minDimension / 2 * 0.56f
        val r = base * (if (active) breathe else 1f) * (1f + lvl * 0.12f)
        // dış ışıma
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = if (active) 0.28f else 0.10f), Color.Transparent), c, r * 1.9f), r * 1.9f, c)
        // halkalar
        for (i in 0..2) {
            val rr = r * (1.16f + i * 0.14f + lvl * 0.25f * (i + 1) / 3f)
            drawCircle(color.copy(alpha = (0.35f - i * 0.1f) * (if (active) 1f else 0.5f)), rr, c, style = Stroke(width = 1.2.dp.toPx()))
        }
        // çekirdek
        drawCircle(
            Brush.radialGradient(listOf(color.copy(alpha = 0.95f), color.copy(alpha = 0.35f), Color(0xFF0A0D13)), c, r),
            r, c
        )
        drawCircle(Color.White.copy(alpha = 0.06f), r * 0.98f, c, style = Stroke(1.dp.toPx()))
        // düşünürken dönen yay
        if (state == AssistantState.PROCESSING || state == AssistantState.STARTING) {
            val ar = r * 1.28f
            drawArc(
                color = RastoColors.BlueSoft, startAngle = rot, sweepAngle = 100f, useCenter = false,
                topLeft = Offset(c.x - ar, c.y - ar), size = Size(ar * 2, ar * 2),
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            )
        }
        // ses dalgası çubukları
        val bars = 9
        val barW = r * 0.075f
        val gap = r * 0.06f
        val total = bars * barW + (bars - 1) * gap
        for (i in 0 until bars) {
            val x = c.x - total / 2 + i * (barW + gap) + barW / 2
            val center = 1f - abs(i - (bars - 1) / 2f) / ((bars - 1) / 2f)
            val motion = when (state) {
                AssistantState.SPEAKING -> 0.35f + 0.65f * abs(sin(phase * 2 + i * 0.7f))
                AssistantState.LISTENING, AssistantState.WAITING_FOR_FOLLOW_UP, AssistantState.WAKE_WORD_DETECTED -> 0.2f + lvl * 0.8f * (0.6f + 0.4f * abs(sin(phase + i)))
                AssistantState.PROCESSING -> 0.25f + 0.25f * abs(sin(phase + i * 0.5f))
                AssistantState.STANDBY -> 0.12f + lvl * 0.5f + 0.06f * abs(sin(phase * 0.5f + i))
                else -> 0.08f
            }
            val h = r * (0.18f + 0.75f * center * motion)
            drawLine(Color.White.copy(alpha = if (active) 0.92f else 0.35f), Offset(x, c.y - h / 2), Offset(x, c.y + h / 2), strokeWidth = barW, cap = StrokeCap.Round)
        }
    }
}

@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(RastoColors.Surface)
            .border(1.dp, RastoColors.Outline, RoundedCornerShape(18.dp))
            .padding(16.dp)
    ) { content() }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = RastoColors.TextDim, modifier = modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp))
}

@Composable
fun StatusChip(icon: ImageVector, label: String, ok: Boolean?, modifier: Modifier = Modifier) {
    val color = when (ok) { true -> RastoColors.Success; false -> RastoColors.Error; null -> RastoColors.Warning }
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(RastoColors.Surface2)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Icon(icon, null, tint = RastoColors.TextDim, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = RastoColors.Text)
    }
}

@Composable
fun NavRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(RastoColors.Surface2), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = RastoColors.BlueSoft, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = RastoColors.TextDim)
    }
}

@Composable
fun SwitchRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = RastoColors.TextDim)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = RastoColors.Blue, checkedThumbColor = Color.White)
        )
    }
}
