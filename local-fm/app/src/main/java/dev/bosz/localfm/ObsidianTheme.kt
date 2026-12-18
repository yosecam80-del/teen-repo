package dev.bosz.localfm
import androidx.compose.ui.draw.drawWithCache

import android.content.Context
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class FmThemeMode(val id: String, val label: String, val shortLabel: String) {
    OBSIDIAN_EMBER("obsidian_ember", "Hắc Diện Hỏa Quang", "Hỏa Quang"),
    CLASSIC_DARK("classic_dark", "Tối cổ điển", "Tối cổ điển")
}

data class FmPalette(
    val bg: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val surfaceAlt: Color,
    val thumbBg: Color,
    val border: Color,
    val borderGlow: Color,
    val accent: Color,
    val accentGold: Color,
    val accentCrimson: Color,
    val accentCore: Color,
    val selectionBg: Color,
    val selectionBorder: Color,
    val green: Color,
    val greenDark: Color,
    val amber: Color,
    val pink: Color,
    val danger: Color,
    val textMain: Color,
    val textSub: Color,
    val isObsidian: Boolean
)

val ObsidianPalette = FmPalette(
    bg = Color(0xFF040406),
    surface = Color(0xFF0D0E13),
    surfaceElevated = Color(0xFF14151D),
    surfaceAlt = Color(0xFF1A1821),
    thumbBg = Color(0xFF15151D),
    border = Color(0xFF2B2220),
    borderGlow = Color(0xFFFF7A1A),
    accent = Color(0xFFFF7A1A),
    accentGold = Color(0xFFFFC857),
    accentCrimson = Color(0xFFE63928),
    accentCore = Color(0xFFFFF2CC),
    selectionBg = Color(0xFF3A180E),
    selectionBorder = Color(0xFFFF8C24),
    green = Color(0xFF34D399),
    greenDark = Color(0xFF064E3B),
    amber = Color(0xFFFFC857),
    pink = Color(0xFFF472B6),
    danger = Color(0xFFF87171),
    textMain = Color(0xFFF6F2EA),
    textSub = Color(0xFF9C948A),
    isObsidian = true
)

val ClassicPalette = FmPalette(
    bg = Color(0xFF090B10),
    surface = Color(0xFF12161F),
    surfaceElevated = Color(0xFF171C28),
    surfaceAlt = Color(0xFF1A202E),
    thumbBg = Color(0xFF1B2130),
    border = Color(0xFF283246),
    borderGlow = Color(0xFF38BDF8),
    accent = Color(0xFF38BDF8),
    accentGold = Color(0xFFFBBF24),
    accentCrimson = Color(0xFF0284C7),
    accentCore = Color(0xFFE0F2FE),
    selectionBg = Color(0xFF0C4A6E),
    selectionBorder = Color(0xFF38BDF8),
    green = Color(0xFF34D399),
    greenDark = Color(0xFF064E3B),
    amber = Color(0xFFFBBF24),
    pink = Color(0xFFF472B6),
    danger = Color(0xFFF87171),
    textMain = Color(0xFFF8FAFC),
    textSub = Color(0xFF9CA3AF),
    isObsidian = false
)

object FmTheme {
    private const val PREF_NAME = "localfm_ui_prefs"
    private const val KEY_MODE = "theme_mode"

    var mode by mutableStateOf(FmThemeMode.OBSIDIAN_EMBER)
        private set

    val c: FmPalette
        get() = if (mode == FmThemeMode.OBSIDIAN_EMBER) ObsidianPalette else ClassicPalette

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val saved = sp.getString(KEY_MODE, FmThemeMode.OBSIDIAN_EMBER.id)
        mode = FmThemeMode.entries.firstOrNull { it.id == saved } ?: FmThemeMode.OBSIDIAN_EMBER
    }

    fun setMode(context: Context, target: FmThemeMode) {
        mode = target
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, target.id)
            .apply()
    }

    fun toggle(context: Context): FmThemeMode {
        val next = if (mode == FmThemeMode.OBSIDIAN_EMBER) FmThemeMode.CLASSIC_DARK else FmThemeMode.OBSIDIAN_EMBER
        setMode(context, next)
        return next
    }
}

private val BACKDROP_STARS = arrayOf(
    floatArrayOf(0.16f, 0.11f, 1.4f),
    floatArrayOf(0.28f, 0.08f, 1.0f),
    floatArrayOf(0.74f, 0.15f, 1.3f),
    floatArrayOf(0.88f, 0.24f, 0.9f),
    floatArrayOf(0.11f, 0.56f, 1.1f),
    floatArrayOf(0.91f, 0.68f, 1.3f),
    floatArrayOf(0.23f, 0.84f, 1.0f)
)

fun Modifier.obsidianBackdrop(): Modifier {
    val pal = FmTheme.c
    if (!pal.isObsidian) return this.background(pal.bg)
    return this
        .background(pal.bg)
        .drawWithCache {
            val w = size.width
            val h = size.height
            val c1 = Offset(w * 0.86f, h * 0.07f)
            val r1 = (w * 0.72f).coerceAtLeast(1f)
            val b1 = Brush.radialGradient(
                colors = listOf(
                    pal.accent.copy(alpha = 0.14f),
                    pal.accentCrimson.copy(alpha = 0.06f),
                    Color.Transparent
                ),
                center = c1,
                radius = r1
            )
            val c2 = Offset(w * 0.14f, h * 0.92f)
            val r2 = (w * 0.65f).coerceAtLeast(1f)
            val b2 = Brush.radialGradient(
                colors = listOf(
                    pal.accentGold.copy(alpha = 0.07f),
                    Color.Transparent
                ),
                center = c2,
                radius = r2
            )
            val starColor = pal.accentCore.copy(alpha = 0.18f)
            val starOffsets = Array(BACKDROP_STARS.size) { i ->
                Offset(w * BACKDROP_STARS[i][0], h * BACKDROP_STARS[i][1])
            }
            val starRadii = FloatArray(BACKDROP_STARS.size) { i ->
                BACKDROP_STARS[i][2].dp.toPx()
            }
            onDrawBehind {
                drawCircle(brush = b1, radius = r1, center = c1)
                drawCircle(brush = b2, radius = r2, center = c2)
                for (i in starOffsets.indices) {
                    drawCircle(color = starColor, radius = starRadii[i], center = starOffsets[i])
                }
            }
        }
}

fun Modifier.emberGlassCard(
    cornerRadius: Dp = 14.dp,
    glowIntensity: Float = 0.22f,
    selected: Boolean = false,
    fillColor: Color? = null
): Modifier {
    val pal = FmTheme.c
    val shape = RoundedCornerShape(cornerRadius)
    val baseFill = fillColor ?: if (selected) pal.selectionBg else pal.surface
    val topFill = if (pal.isObsidian) {
        if (selected) pal.selectionBg else pal.surfaceElevated
    } else {
        baseFill
    }
    val topBorder = when {
        selected -> pal.selectionBorder.copy(alpha = 0.92f)
        pal.isObsidian && glowIntensity >= 0.4f -> pal.accentGold.copy(alpha = 0.72f)
        pal.isObsidian -> pal.accent.copy(alpha = 0.34f)
        else -> pal.border
    }
    val bottomBorder = when {
        selected -> pal.accent.copy(alpha = 0.45f)
        pal.isObsidian -> pal.border.copy(alpha = 0.85f)
        else -> pal.border
    }
    val hasGlow = pal.isObsidian && (glowIntensity > 0.05f || selected)
    val baseMod = if (hasGlow) {
        val alpha = if (selected) 0.24f else (glowIntensity * 0.28f).coerceIn(0f, 0.26f)
        val glowColors = listOf(
            pal.accent.copy(alpha = alpha),
            pal.accentCrimson.copy(alpha = alpha * 0.4f),
            Color.Transparent
        )
        this.drawWithCache {
            val r = (maxOf(size.width, size.height) * 0.68f).coerceAtLeast(1f)
            val center = Offset(size.width * 0.5f, size.height * 0.35f)
            val brush = Brush.radialGradient(colors = glowColors, center = center, radius = r)
            onDrawBehind {
                drawCircle(brush = brush, radius = r, center = center)
            }
        }
    } else {
        this
    }
    return baseMod
        .clip(shape)
        .background(
            brush = Brush.verticalGradient(
                colors = listOf(topFill, baseFill)
            )
        )
        .border(
            width = if (selected || glowIntensity >= 0.4f) 1.dp else 0.8.dp,
            brush = Brush.verticalGradient(
                colors = listOf(topBorder, bottomBorder)
            ),
            shape = shape
        )
}

fun Modifier.pressSpring(
    onClick: () -> Unit,
    enabled: Boolean = true
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.97f else 1f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 520f),
        label = "press_spring"
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clickable(
            interactionSource = interaction,
            indication = null,
            enabled = enabled,
            onClick = onClick
        )
}

@Composable
fun EmberProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp
) {
    val pal = FmTheme.c
    val clamped = progress.coerceIn(0f, 1f)
    val inf = rememberInfiniteTransition(label = "ember_bar")
    val shimmerX by inf.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmer_x"
    )
    val shape = RoundedCornerShape(height / 2)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .drawBehind {
                if (pal.isObsidian && clamped > 0.02f) {
                    val fillW = size.width * clamped
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                pal.accentCrimson.copy(alpha = 0.25f),
                                pal.accent.copy(alpha = 0.34f),
                                pal.accentGold.copy(alpha = 0.28f)
                            ),
                            startX = 0f,
                            endX = fillW
                        ),
                        topLeft = Offset(0f, -3.dp.toPx()),
                        size = Size(fillW, size.height + 6.dp.toPx()),
                        cornerRadius = CornerRadius(height.toPx(), height.toPx())
                    )
                }
            }
            .clip(shape)
            .background(pal.surfaceAlt)
    ) {
        if (clamped > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(
                        brush = if (pal.isObsidian) {
                            Brush.horizontalGradient(
                                colors = listOf(
                                    pal.accentCrimson,
                                    pal.accent,
                                    pal.accentGold,
                                    pal.accentCore
                                )
                            )
                        } else {
                            Brush.horizontalGradient(listOf(pal.accentCrimson, pal.accent))
                        }
                    )
                    .drawBehind {
                        if (pal.isObsidian) {
                            val sx = size.width * shimmerX
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.White.copy(alpha = 0.35f),
                                        Color.Transparent
                                    ),
                                    startX = sx - size.width * 0.25f,
                                    endX = sx + size.width * 0.25f
                                )
                            )
                        }
                    }
            )
        }
    }
}

@Composable
fun EmberCategoryGlyph(
    kind: String,
    tint: Color = FmTheme.c.accentGold,
    size: Dp = 24.dp
) {
    val pal = FmTheme.c
    Canvas(modifier = Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = (w * 0.085f).coerceAtLeast(1.8f)
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (pal.isObsidian) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(tint.copy(alpha = 0.26f), Color.Transparent),
                    center = Offset(w * 0.5f, h * 0.5f),
                    radius = w * 0.65f
                ),
                radius = w * 0.65f,
                center = Offset(w * 0.5f, h * 0.5f)
            )
        }
        when (kind) {
            "storage" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.16f),
                    size = Size(w * 0.64f, h * 0.68f),
                    cornerRadius = CornerRadius(w * 0.12f, w * 0.12f),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.28f, h * 0.38f), Offset(w * 0.72f, h * 0.38f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.28f, h * 0.58f), Offset(w * 0.56f, h * 0.58f), sw, StrokeCap.Round)
            }
            "download" -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.16f), Offset(w * 0.5f, h * 0.62f), sw, StrokeCap.Round)
                val p = Path().apply {
                    moveTo(w * 0.32f, h * 0.46f)
                    lineTo(w * 0.5f, h * 0.64f)
                    lineTo(w * 0.68f, h * 0.46f)
                }
                drawPath(p, tint, style = stroke)
                drawLine(tint, Offset(w * 0.22f, h * 0.80f), Offset(w * 0.78f, h * 0.80f), sw, StrokeCap.Round)
            }
            "images" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.15f, h * 0.20f),
                    size = Size(w * 0.70f, h * 0.60f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke
                )
                drawCircle(tint, radius = w * 0.07f, center = Offset(w * 0.34f, h * 0.38f))
                val m = Path().apply {
                    moveTo(w * 0.22f, h * 0.70f)
                    lineTo(w * 0.44f, h * 0.50f)
                    lineTo(w * 0.57f, h * 0.62f)
                    lineTo(w * 0.68f, h * 0.46f)
                    lineTo(w * 0.79f, h * 0.70f)
                }
                drawPath(m, tint, style = stroke)
            }
            "videos" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.15f, h * 0.22f),
                    size = Size(w * 0.70f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.11f, w * 0.11f),
                    style = stroke
                )
                val tri = Path().apply {
                    moveTo(w * 0.43f, h * 0.37f)
                    lineTo(w * 0.64f, h * 0.50f)
                    lineTo(w * 0.43f, h * 0.63f)
                    close()
                }
                drawPath(tri, tint, style = stroke)
            }
            "audio" -> {
                val p = Path().apply {
                    moveTo(w * 0.38f, h * 0.68f)
                    lineTo(w * 0.38f, h * 0.26f)
                    lineTo(w * 0.72f, h * 0.20f)
                    lineTo(w * 0.72f, h * 0.62f)
                }
                drawPath(p, tint, style = stroke)
                drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.30f, h * 0.70f), style = stroke)
                drawCircle(tint, radius = w * 0.10f, center = Offset(w * 0.64f, h * 0.64f), style = stroke)
            }
            "docs" -> {
                val doc = Path().apply {
                    moveTo(w * 0.24f, h * 0.16f)
                    lineTo(w * 0.60f, h * 0.16f)
                    lineTo(w * 0.76f, h * 0.32f)
                    lineTo(w * 0.76f, h * 0.84f)
                    lineTo(w * 0.24f, h * 0.84f)
                    close()
                }
                drawPath(doc, tint, style = stroke)
                drawLine(tint, Offset(w * 0.34f, h * 0.46f), Offset(w * 0.66f, h * 0.46f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.34f, h * 0.64f), Offset(w * 0.58f, h * 0.64f), sw, StrokeCap.Round)
            }
            "apk" -> {
                val hex = Path().apply {
                    moveTo(w * 0.50f, h * 0.14f)
                    lineTo(w * 0.82f, h * 0.32f)
                    lineTo(w * 0.82f, h * 0.68f)
                    lineTo(w * 0.50f, h * 0.86f)
                    lineTo(w * 0.18f, h * 0.68f)
                    lineTo(w * 0.18f, h * 0.32f)
                    close()
                }
                drawPath(hex, tint, style = stroke)
                drawLine(tint, Offset(w * 0.50f, h * 0.34f), Offset(w * 0.50f, h * 0.64f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.37f, h * 0.52f), Offset(w * 0.50f, h * 0.65f), sw, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.63f, h * 0.52f), Offset(w * 0.50f, h * 0.65f), sw, StrokeCap.Round)
            }
            "termux" -> {
                val arrow = Path().apply {
                    moveTo(w * 0.22f, h * 0.30f)
                    lineTo(w * 0.46f, h * 0.50f)
                    lineTo(w * 0.22f, h * 0.70f)
                }
                drawPath(arrow, tint, style = stroke)
                drawLine(tint, Offset(w * 0.52f, h * 0.70f), Offset(w * 0.80f, h * 0.70f), sw, StrokeCap.Round)
            }
            "deep" -> {
                drawCircle(tint, radius = w * 0.34f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawCircle(tint, radius = w * 0.15f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
                drawCircle(tint, radius = w * 0.04f, center = Offset(w * 0.50f, h * 0.50f))
            }
            "archive" -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.18f, h * 0.18f),
                    size = Size(w * 0.64f, h * 0.64f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.50f, h * 0.22f), Offset(w * 0.50f, h * 0.78f), sw * 0.8f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, h * 0.36f), Offset(w * 0.58f, h * 0.36f), sw * 0.8f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, h * 0.50f), Offset(w * 0.58f, h * 0.50f), sw * 0.8f, StrokeCap.Round)
                drawLine(tint, Offset(w * 0.42f, h * 0.64f), Offset(w * 0.58f, h * 0.64f), sw * 0.8f, StrokeCap.Round)
            }
            "ai" -> {
                val star = Path().apply {
                    moveTo(w * 0.50f, h * 0.12f)
                    quadraticTo(w * 0.53f, h * 0.47f, w * 0.88f, h * 0.50f)
                    quadraticTo(w * 0.53f, h * 0.53f, w * 0.50f, h * 0.88f)
                    quadraticTo(w * 0.47f, h * 0.53f, w * 0.12f, h * 0.50f)
                    quadraticTo(w * 0.47f, h * 0.47f, w * 0.50f, h * 0.12f)
                    close()
                }
                drawPath(star, tint, style = stroke)
            }
            else -> {
                drawCircle(tint, radius = w * 0.28f, center = Offset(w * 0.50f, h * 0.50f), style = stroke)
            }
        }
    }
}


@Composable
fun EmberStorageRing(
    progress: Float,
    modifier: Modifier = Modifier,
    size: Dp = 86.dp,
    strokeWidth: Dp = 8.dp
) {
    val pal = FmTheme.c
    val clamped = progress.coerceIn(0f, 1f)
    val pct = (clamped * 100f).toInt()
    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val sw = strokeWidth.toPx()
            val inset = sw * 0.65f
            val arcSize = Size(this.size.width - inset * 2f, this.size.height - inset * 2f)
            val topLeft = Offset(inset, inset)
            if (pal.isObsidian) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            pal.accent.copy(alpha = 0.22f),
                            pal.accentCrimson.copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        center = Offset(this.size.width * 0.5f, this.size.height * 0.5f),
                        radius = this.size.width * 0.58f
                    ),
                    radius = this.size.width * 0.58f,
                    center = Offset(this.size.width * 0.5f, this.size.height * 0.5f)
                )
            }
            drawArc(
                color = pal.surfaceAlt,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = sw, cap = StrokeCap.Round)
            )
            if (clamped > 0.01f) {
                val sweep = 360f * clamped
                val brush = if (pal.isObsidian) {
                    Brush.sweepGradient(
                        colors = listOf(
                            pal.accentGold,
                            pal.accent,
                            pal.accentCrimson,
                            pal.accentGold
                        )
                    )
                } else {
                    Brush.sweepGradient(listOf(pal.accent, pal.accentCrimson, pal.accent))
                }
                drawArc(
                    brush = brush,
                    startAngle = -90f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = sw, cap = StrokeCap.Round)
                )
            }
        }
        Text(
            text = "$pct%",
            color = pal.textMain,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
