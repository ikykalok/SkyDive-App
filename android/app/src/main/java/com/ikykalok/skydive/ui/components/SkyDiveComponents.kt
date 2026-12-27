package com.ikykalok.skydive.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ikykalok.skydive.ui.theme.SkyDiveColors
import kotlin.math.sin

@Composable
fun StationeryCard(
    modifier: Modifier = Modifier,
    containerColor: Color = SkyDiveColors.PaperElevated,
    borderColor: Color = SkyDiveColors.Hairline,
    borderWidthDp: Float = 1f,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(borderWidthDp.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
fun CapsulePrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    containerColor: Color = SkyDiveColors.AccentTeal,
    enabled: Boolean = true
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(110), label = "btnScale")

    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = SkyDiveColors.White,
            disabledContainerColor = SkyDiveColors.SurfaceBand,
            disabledContentColor = SkyDiveColors.SoftInk
        ),
        modifier = modifier
            .scale(scale)
            .height(44.dp)
    ) {
        Text(text = text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    }
}

@Composable
fun CapsuleGhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(110), label = "ghostScale")

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        shape = CircleShape,
        border = BorderStroke(1.dp, SkyDiveColors.Hairline),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (pressed) SkyDiveColors.SurfaceBand else SkyDiveColors.PaperElevated,
            contentColor = SkyDiveColors.Ink
        ),
        modifier = modifier
            .scale(scale)
            .height(40.dp)
    ) {
        Text(text = text, fontWeight = FontWeight.Medium, fontSize = 13.sp)
    }
}

@Composable
fun StatusPill(
    label: String,
    ok: Boolean,
    onClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val dotColor = if (ok) SkyDiveColors.AccentTeal else SkyDiveColors.Amber
    val bgColor = if (ok) SkyDiveColors.CardActive else SkyDiveColors.Blush.copy(alpha = 0.55f)
    Surface(
        modifier = modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = bgColor,
        border = BorderStroke(1.dp, SkyDiveColors.Hairline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(dotColor, CircleShape)
            )
            Spacer(Modifier.width(6.dp))
            Text(text = label, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = SkyDiveColors.Ink)
        }
    }
}

@Composable
fun ModeSelectorCard(
    title: String,
    description: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) SkyDiveColors.CardActive else SkyDiveColors.PaperElevated,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) SkyDiveColors.AccentTeal else SkyDiveColors.Hairline
        )
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) SkyDiveColors.Ink else SkyDiveColors.SoftInk
                )
                if (selected) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "• Active",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SkyDiveColors.AccentTeal
                    )
                }
            }
            Text(
                text = description,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = SkyDiveColors.CardSoftInk
            )
        }
    }
}

/** 5-bar animated Deep Forest Teal waveform matching DESIGN.md. */
@Composable
fun WaveformBars(
    active: Boolean,
    rms: Float = 0.4f,
    modifier: Modifier = Modifier
) {
    val restRatios = listOf(0.5f, 0.75f, 1.0f, 0.75f, 0.5f)
    val transition = rememberInfiniteTransition(label = "wave")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2).toFloat(),
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Restart),
        label = "wavePhase"
    )
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        restRatios.forEachIndexed { idx, ratio ->
            val wave = if (active) (0.45f + 0.55f * ((sin(phase - idx * 0.78f) + 1f) / 2f)) * (0.4f + 0.6f * rms) else 0.25f
            val h = (6f + 22f * ratio * wave).dp
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(h)
                    .background(
                        color = if (active) SkyDiveColors.AccentTeal else SkyDiveColors.SoftInk,
                        shape = CircleShape
                    )
            )
        }
    }
}
