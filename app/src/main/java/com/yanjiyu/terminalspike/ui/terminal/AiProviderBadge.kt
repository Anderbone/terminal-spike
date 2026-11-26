package com.yanjiyu.terminalspike.ui.terminal

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yanjiyu.terminalspike.settings.AiAgent
import com.yanjiyu.terminalspike.settings.AiProvider

/**
 * A small provider badge for an AI agent entry. These are the app's own simple drawings in each
 * provider's colours, not reproductions of trademarked logos.
 */
@Composable
internal fun AiProviderBadge(agent: AiAgent, modifier: Modifier = Modifier, size: Dp = 38.dp) {
    val provider = agent.provider
    val background: Brush = when (provider) {
        AiProvider.OPENAI -> Brush.linearGradient(listOf(Color(0xFF2B2B2B), Color(0xFF0A0A0A)))
        AiProvider.ANTHROPIC -> Brush.linearGradient(listOf(Color(0xFFE08A6A), Color(0xFFC96442)))
        AiProvider.GOOGLE -> Brush.linearGradient(listOf(Color(0xFF4285F4), Color(0xFF9B72CB), Color(0xFFD96570)))
        AiProvider.PI -> Brush.linearGradient(listOf(Color(0xFF3A4A5E), Color(0xFF1E2835)))
        AiProvider.OPENCODE -> Brush.linearGradient(listOf(Color(0xFF26262B), Color(0xFF131316)))
        AiProvider.OTHER -> Brush.linearGradient(
            listOf(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.tertiaryContainer),
        )
    }
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(background),
        contentAlignment = Alignment.Center,
    ) {
        when (provider) {
            AiProvider.PI -> Text(
                "π", color = Color.White, fontSize = (size.value * 0.52f).sp,
                fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Serif,
            )
            AiProvider.OTHER -> Text(
                agent.name.trim().firstOrNull()?.uppercase() ?: "?",
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontSize = (size.value * 0.44f).sp, fontWeight = FontWeight.SemiBold,
            )
            else -> Canvas(Modifier.fillMaxSize().padding(size * 0.22f)) {
                val w = this.size.width
                val c = center
                when (provider) {
                    AiProvider.OPENAI -> {
                        // Six interlocking petals around the centre.
                        val stroke = Stroke(w * 0.085f, cap = StrokeCap.Round)
                        repeat(6) { i ->
                            rotate(i * 60f, c) {
                                drawRoundRect(
                                    Color.White, topLeft = Offset(c.x - w * 0.14f, c.y - w * 0.48f),
                                    size = Size(w * 0.28f, w * 0.56f),
                                    cornerRadius = CornerRadius(w * 0.14f), style = stroke,
                                )
                            }
                        }
                    }
                    AiProvider.ANTHROPIC -> {
                        // A radiating spark of rays with alternating lengths.
                        repeat(12) { i ->
                            rotate(i * 30f, c) {
                                val length = if (i % 2 == 0) 0.5f else 0.36f
                                drawLine(
                                    Color.White, Offset(c.x, c.y - w * 0.06f), Offset(c.x, c.y - w * length),
                                    strokeWidth = w * 0.11f, cap = StrokeCap.Round,
                                )
                            }
                        }
                    }
                    AiProvider.GOOGLE -> {
                        // An arch lifting off a baseline.
                        val path = Path().apply {
                            moveTo(c.x - w * 0.42f, c.y + w * 0.36f)
                            cubicTo(c.x - w * 0.34f, c.y - w * 0.52f, c.x + w * 0.34f, c.y - w * 0.52f, c.x + w * 0.42f, c.y + w * 0.36f)
                        }
                        drawPath(path, Color.White, style = Stroke(w * 0.14f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                        drawCircle(Color.White, w * 0.08f, Offset(c.x, c.y - w * 0.36f))
                    }
                    AiProvider.OPENCODE -> {
                        // A framed block cursor.
                        drawRoundRect(
                            Color.White, topLeft = Offset(c.x - w * 0.42f, c.y - w * 0.42f), size = Size(w * 0.84f, w * 0.84f),
                            cornerRadius = CornerRadius(w * 0.12f), style = Stroke(w * 0.09f),
                        )
                        drawRoundRect(
                            Color.White, topLeft = Offset(c.x - w * 0.14f, c.y - w * 0.2f), size = Size(w * 0.28f, w * 0.4f),
                            cornerRadius = CornerRadius(w * 0.04f),
                        )
                    }
                    else -> Unit
                }
            }
        }
    }
}
