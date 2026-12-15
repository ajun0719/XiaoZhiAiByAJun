package com.ajun.xiaozhi.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * 语音波形：录音时跟随音量起伏，AI 说话时自己跳（没有麦克风输入也能有动画），空闲时轻微呼吸。
 */
@Composable
fun VoiceWaveform(
    amplitude: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
    barCount: Int = 44,
    /** AI 正在说话：没有麦克风数据，用自走波形表示"在出声" */
    talking: Boolean = false,
    color: Color = MaterialTheme.colorScheme.primary,
    colorEnd: Color = MaterialTheme.colorScheme.secondary
) {
    val transition = rememberInfiniteTransition(label = "waveform")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(2600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "t"
    )

    val level = when {
        // 说话中：没有麦克风幅度，用两条不同频率的正弦叠加，看起来像正常说话的起伏
        talking -> (0.55f + 0.42f * abs(sin(t * PI * 5f).toFloat()) *
            abs(sin(t * PI * 1.7f + 0.6f).toFloat())).coerceIn(0.28f, 1f)
        active -> (amplitude * 9f).coerceIn(0.05f, 1f)
        else -> 0.10f
    }
    val lively = active || talking

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val slot = w / barCount
        val barW = (slot * 0.40f).coerceAtLeast(2f)
        val radius = CornerRadius(barW / 2f, barW / 2f)

        for (i in 0 until barCount) {
            val p = i.toFloat() / (barCount - 1)
            val envelope = sin(p * PI).toFloat().coerceIn(0f, 1f)
            val wobble = abs(sin(p * PI * 3.1f + t * PI * 2f)).toFloat()
            val breathe = if (lively) 1f else (0.7f + 0.3f * sin(t * PI * 2f).toFloat())
            val factor = (0.22f + 0.78f * wobble) * envelope * level * breathe
            val barH = (h * factor).coerceIn(barW, h)

            val x = i * slot + (slot - barW) / 2f
            val y = (h - barH) / 2f
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(color, colorEnd),
                    startX = 0f,
                    endX = w
                ),
                topLeft = Offset(x, y),
                size = Size(barW, barH),
                cornerRadius = radius,
                alpha = 0.35f + 0.65f * envelope
            )
        }
    }
}
