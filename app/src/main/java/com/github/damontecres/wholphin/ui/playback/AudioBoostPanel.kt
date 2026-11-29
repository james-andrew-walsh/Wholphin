package com.github.damontecres.wholphin.ui.playback

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.ui.PreviewTvSpec
import com.github.damontecres.wholphin.ui.theme.WholphinTheme
import com.github.damontecres.wholphin.ui.tryRequestFocus
import com.github.damontecres.wholphin.util.audio.AudioBoostMeter
import com.github.damontecres.wholphin.util.audio.AudioBoostParams
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Where a needle of a VU meter points, 0 being all the way left and 1 the end of the scale.
 *
 * As on a real one it follows the voltage, so the scale is wide at the top. 0 VU is
 * [REFERENCE_DB] below full scale.
 */
internal fun vuDeflection(db: Float): Float = vuPosition(db - REFERENCE_DB).coerceIn(0f, MAX_DEFLECTION)

private fun vuPosition(vu: Float): Float = 10f.pow((vu - 3f) / 20f)

private const val REFERENCE_DB = -18f

/** The needle stops a little past the end of the scale */
private const val MAX_DEFLECTION = 1.06f

/**
 * Moves as a needle does: with some weight, and a little too far
 */
internal class Needle {
    var position by mutableFloatStateOf(0f)
        private set
    private var speed = 0f

    fun move(
        target: Float,
        seconds: Float,
    ) {
        // Small steps, as it would swing by itself with a slow frame
        var remaining = seconds.coerceAtMost(0.25f)
        while (remaining > 0f) {
            val step = remaining.coerceAtMost(0.004f)
            speed += (STIFFNESS * (target - position) - DAMPING * speed) * step
            position += speed * step
            if (position < 0f) {
                position = 0f
                speed = 0f
            } else if (position > MAX_DEFLECTION) {
                position = MAX_DEFLECTION
                speed = 0f
            }
            remaining -= step
        }
    }

    companion object {
        // Reaches a level in about 0.3 seconds
        private const val STIFFNESS = 180f
        private const val DAMPING = 21f
    }
}

/**
 * The audio boost as a piece of studio equipment, with a knob for the level and a needle that shows the
 * dialogue
 */
@Composable
fun AudioBoostPanel(
    level: Int,
    meter: AudioBoostMeter,
    audioDecoded: Boolean,
    isPlaying: () -> Boolean,
    onChangeLevel: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.tryRequestFocus() }

    val before = remember { Needle() }
    val after = remember { Needle() }
    var noSignal by remember { mutableStateOf(false) }
    val currentIsPlaying by rememberUpdatedState(isPlaying)
    LaunchedEffect(meter) {
        var last = withFrameNanos { it }
        var secondsWithout = 0f
        while (true) {
            withFrameNanos { now ->
                val seconds = (now - last) / 1_000_000_000f
                last = now
                val playing = currentIsPlaying()
                val levels = if (playing) meter.current() else null
                before.move(levels?.let { vuDeflection(it.beforeDb) } ?: 0f, seconds)
                after.move(levels?.let { vuDeflection(it.afterDb) } ?: 0f, seconds)
                secondsWithout = if (playing && levels == null) secondsWithout + seconds else 0f
                noSignal = secondsWithout > 3f
            }
        }
    }

    val knob by animateFloatAsState(
        targetValue = level.toFloat(),
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "knob",
    )
    val lamp by animateFloatAsState(if (level > 0) 1f else 0f, label = "lamp")

    val title = stringResource(R.string.audio_boost)
    val options = stringArrayResource(R.array.audio_boost_options)
    val labels =
        PanelLabels(
            title = title.uppercase(),
            meter = stringResource(R.string.audio_boost_meter).uppercase(),
            before = stringResource(R.string.audio_boost_original).uppercase(),
            after = stringResource(R.string.audio_boost_boosted).uppercase(),
            off = options[0].uppercase(),
            unavailable = stringResource(R.string.audio_boost_unavailable),
        )
    val unavailable = level > 0 && noSignal && !audioDecoded
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr

    val density = LocalDensity.current
    Box(modifier) {
        CompositionLocalProvider(LocalDensity provides Density(density.density * SCALE)) {
            Faceplate(
                labels = labels,
                level = level,
                before = before,
                after = after,
                knob = { knob },
                lamp = { lamp },
                unavailable = unavailable,
                modifier =
                    Modifier
                        .semantics {
                            contentDescription = title
                            stateDescription = options[level]
                        }.focusRequester(focusRequester)
                        .onKeyEvent {
                            val change =
                                when (it.key) {
                                    Key.DirectionRight -> if (isLtr) 1 else -1
                                    Key.DirectionLeft -> if (isLtr) -1 else 1
                                    Key.DirectionUp -> 1
                                    Key.DirectionDown -> -1
                                    else -> return@onKeyEvent false
                                }
                            if (it.type == KeyEventType.KeyDown) {
                                val new = (level + change).coerceIn(0, AudioBoostParams.MAX_LEVEL)
                                if (new != level) onChangeLevel(new)
                            }
                            true
                        }.focusable(),
            )
        }
    }
}

/** The panel is drawn at this much of its design size */
private const val SCALE = 0.5f

@Composable
private fun Faceplate(
    labels: PanelLabels,
    level: Int,
    before: Needle,
    after: Needle,
    knob: () -> Float,
    lamp: () -> Float,
    unavailable: Boolean,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    Box(
        modifier
            .size(width = 620.dp, height = 236.dp)
            .drawWithCache {
                onDrawBehind {
                    drawFaceplate()
                    drawMeterFace(textMeasurer, labels, lamp())
                }
            },
    ) {
        Canvas(Modifier.matchParentSize()) {
            drawNeedles(before.position, after.position, lamp())
            drawKnob(textMeasurer, labels, knob(), level)
            drawLamp(lamp())
            drawLegend(textMeasurer, labels, unavailable)
        }
    }
}

private class PanelLabels(
    val title: String,
    val meter: String,
    val before: String,
    val after: String,
    val off: String,
    val unavailable: String,
)

private val PlateLight = Color(0xFF4A5450)
private val PlateDark = Color(0xFF2A312E)
private val Engraved = Color(0xFFE9E2CC)
private val FaceOff = Color(0xFF8A7F66)
private val FaceOffEdge = Color(0xFF5E5644)
private val FaceOn = Color(0xFFFFF0C4)
private val FaceOnEdge = Color(0xFFE2B866)
private val Ink = Color(0xFF1E1A14)
private val RedInk = Color(0xFFB3261A)

private fun DrawScope.meterRect(): Rect {
    val margin = 22.dp.toPx()
    return Rect(Offset(margin, margin), Size(size.width * 0.56f, size.height - 2 * margin))
}

private fun Rect.pivot() = Offset(center.x, bottom + height * 0.28f)

private fun Rect.scaleRadius() = height * 0.92f

/** The angle from straight up, in degrees */
private fun needleAngle(deflection: Float) = -44f + 88f * deflection

private fun Offset.polar(
    angle: Float,
    radius: Float,
): Offset {
    val radians = Math.toRadians(angle.toDouble())
    return Offset(x + radius * sin(radians).toFloat(), y - radius * cos(radians).toFloat())
}

private fun DrawScope.drawFaceplate() {
    val corner = CornerRadius(10.dp.toPx())
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(PlateLight, PlateDark)),
        cornerRadius = corner,
    )
    // Brushed metal
    val line = 1.dp.toPx()
    val inset = 6.dp.toPx()
    var y = inset
    var i = 0
    while (y < size.height - inset) {
        // Uneven, but the same every time
        val alpha = ((i * 73) % 17) / 17f * 0.05f
        drawLine(
            color = if (i % 2 == 0) Color.White.copy(alpha = alpha) else Color.Black.copy(alpha = alpha),
            start = Offset(inset, y),
            end = Offset(size.width - inset, y),
            strokeWidth = line,
        )
        y += line * 1.5f
        i++
    }
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.6f))),
        cornerRadius = corner,
        style = Stroke(1.5.dp.toPx()),
    )
    val screw = 11.dp.toPx()
    listOf(
        Offset(screw, screw) to 20f,
        Offset(size.width - screw, screw) to 75f,
        Offset(screw, size.height - screw) to 130f,
        Offset(size.width - screw, size.height - screw) to 50f,
    ).forEach { (center, angle) -> drawScrew(center, angle) }
}

private fun DrawScope.drawScrew(
    center: Offset,
    angle: Float,
) {
    val radius = 4.5.dp.toPx()
    drawCircle(Color.Black.copy(alpha = 0.5f), radius * 1.2f, center)
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFFD8D4C8), Color(0xFF6F6C64)),
            center = center - Offset(radius * 0.4f, radius * 0.4f),
            radius = radius * 1.6f,
        ),
        radius,
        center,
    )
    rotate(angle, center) {
        drawLine(
            Color(0xFF2B2925),
            center - Offset(radius * 0.8f, 0f),
            center + Offset(radius * 0.8f, 0f),
            1.2.dp.toPx(),
        )
    }
}

private fun lerpColor(
    from: Color,
    to: Color,
    amount: Float,
) = lerp(from, to, amount.coerceIn(0f, 1f))

private fun DrawScope.drawMeterFace(
    textMeasurer: TextMeasurer,
    labels: PanelLabels,
    lamp: Float,
) {
    val rect = meterRect()
    val bezel = 7.dp.toPx()
    drawRoundRect(
        Brush.verticalGradient(listOf(Color(0xFF050505), Color(0xFF3A3A38)), rect.top - bezel, rect.bottom + bezel),
        topLeft = rect.topLeft - Offset(bezel, bezel),
        size = Size(rect.width + 2 * bezel, rect.height + 2 * bezel),
        cornerRadius = CornerRadius(9.dp.toPx()),
    )
    drawRoundRect(
        Brush.radialGradient(
            listOf(lerpColor(FaceOff, FaceOn, lamp), lerpColor(FaceOffEdge, FaceOnEdge, lamp)),
            center = Offset(rect.center.x, rect.bottom),
            radius = rect.width * 0.75f,
        ),
        topLeft = rect.topLeft,
        size = rect.size,
        cornerRadius = CornerRadius(4.dp.toPx()),
    )

    val pivot = rect.pivot()
    val radius = rect.scaleRadius()
    val arc = Rect(pivot, radius)

    fun drawArcBetween(
        from: Float,
        to: Float,
        color: Color,
        width: Float,
    ) = drawArc(
        color = color,
        startAngle = needleAngle(from) - 90f,
        sweepAngle = needleAngle(to) - needleAngle(from),
        useCenter = false,
        topLeft = arc.topLeft,
        size = arc.size,
        style = Stroke(width),
    )
    val zero = vuPosition(0f)
    drawArcBetween(0f, zero, Ink, 1.6.dp.toPx())
    drawArcBetween(zero, 1f, RedInk, 5.dp.toPx())

    listOf(-20, -10, -7, -5, -3, -2, -1, 0, 1, 2, 3).forEach { vu ->
        val angle = needleAngle(vuPosition(vu.toFloat()))
        val color = if (vu > 0) RedInk else Ink
        drawLine(
            color,
            pivot.polar(angle, radius),
            pivot.polar(angle, radius + 8.dp.toPx()),
            1.8.dp.toPx(),
        )
        // Too close together for all of them
        if (vu != -2 && vu != 2) {
            drawCenteredText(
                textMeasurer,
                if (vu > 0) "+$vu" else "${-vu}",
                pivot.polar(angle, radius + 20.dp.toPx()),
                17.sp,
                color,
                rotation = angle,
            )
        }
    }
    drawCenteredText(
        textMeasurer,
        "VU",
        Offset(rect.center.x, rect.top + rect.height * 0.62f),
        30.sp,
        Ink,
        family = FontFamily.Serif,
    )
    drawCenteredText(
        textMeasurer,
        labels.meter,
        Offset(rect.center.x, rect.top + rect.height * 0.79f),
        15.sp,
        Ink,
        spacing = 2.sp,
    )
}

private fun DrawScope.drawNeedles(
    before: Float,
    after: Float,
    lamp: Float,
) {
    val rect = meterRect()
    val glass =
        Path().apply {
            addRoundRect(RoundRect(rect, CornerRadius(4.dp.toPx())))
        }
    val pivot = rect.pivot()
    val length = rect.scaleRadius() + 6.dp.toPx()
    clipPath(glass) {
        // What the dialogue is without the boost
        drawLine(
            RedInk.copy(alpha = 0.7f * lamp),
            pivot,
            pivot.polar(needleAngle(before), length),
            1.5.dp.toPx(),
        )
        val shadow = Offset(3.dp.toPx(), 4.dp.toPx())
        drawLine(
            Color.Black.copy(alpha = 0.22f),
            pivot + shadow,
            pivot.polar(needleAngle(after), length) + shadow,
            3.dp.toPx(),
            StrokeCap.Round,
        )
        drawLine(
            Color(0xFF0B0907),
            pivot,
            pivot.polar(needleAngle(after), length),
            2.2.dp.toPx(),
            StrokeCap.Round,
        )
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0xFF4A4743), Color(0xFF0E0D0B)),
                center = pivot - Offset(0f, rect.height * 0.3f),
                radius = rect.height * 0.5f,
            ),
            radius = rect.height * 0.4f,
            center = pivot,
        )
        // Shade from the edge, and a reflection on the glass
        drawRect(
            Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent),
                rect.top,
                rect.top + rect.height * 0.18f,
            ),
            rect.topLeft,
            rect.size,
        )
        val reflection =
            Path().apply {
                moveTo(rect.left, rect.top)
                lineTo(rect.left + rect.width * 0.42f, rect.top)
                lineTo(rect.left + rect.width * 0.18f, rect.bottom)
                lineTo(rect.left, rect.bottom)
                close()
            }
        drawPath(
            reflection,
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                rect.topLeft,
                rect.bottomRight,
            ),
        )
    }
}

/**
 * A meter small enough for a button
 *
 * @param color of the outline while the boost is off, when it is not lit
 */
internal fun DrawScope.drawMiniVuMeter(
    level: Int,
    color: Color,
) {
    val on = level > 0
    val width = size.width * 0.92f
    val height = width * 0.8f
    val face = Rect(Offset((size.width - width) / 2, (size.height - height) / 2), Size(width, height))
    val line = size.width * 0.07f
    val corner = CornerRadius(size.width * 0.14f)
    val ink = if (on) Ink else color
    val path = Path().apply { addRoundRect(RoundRect(face.deflate(line / 2), corner)) }
    if (on) drawPath(path, Brush.verticalGradient(listOf(FaceOnEdge, FaceOn), face.top, face.bottom))
    clipPath(path) {
        val pivot = Offset(face.center.x, face.bottom + height * 0.1f)
        val radius = height * 0.72f
        val arc = Rect(pivot, radius)

        fun drawScale(
            from: Float,
            to: Float,
            scaleColor: Color,
        ) = drawArc(
            color = scaleColor,
            startAngle = from - 90f,
            sweepAngle = to - from,
            useCenter = false,
            topLeft = arc.topLeft,
            size = arc.size,
            style = Stroke(line),
        )
        drawScale(-48f, 18f, ink)
        drawScale(18f, 48f, if (on) RedInk else ink)
        drawLine(
            ink,
            pivot,
            pivot.polar(-40f + 26f * level, radius * 1.02f),
            line * 1.1f,
            StrokeCap.Round,
        )
        drawCircle(ink, height * 0.2f, pivot)
    }
    drawRoundRect(
        color = if (on) Color.Black else color,
        topLeft = face.topLeft + Offset(line / 2, line / 2),
        size = Size(face.width - line, face.height - line),
        cornerRadius = corner,
        style = Stroke(line),
    )
}

/** The middle of the part to the right of the meter */
private fun DrawScope.controlsCenterX() = (meterRect().right + 7.dp.toPx() + size.width) / 2

private fun DrawScope.knobCenter() = Offset(controlsCenterX(), size.height * 0.56f)

private fun knobAngle(level: Float) = -75f + 50f * level

private fun DrawScope.drawKnob(
    textMeasurer: TextMeasurer,
    labels: PanelLabels,
    position: Float,
    level: Int,
) {
    val center = knobCenter()
    val radius = 44.dp.toPx()
    for (i in 0..AudioBoostParams.MAX_LEVEL) {
        val angle = knobAngle(i.toFloat())
        val color = if (i == level) Color(0xFFFFC65C) else Engraved.copy(alpha = 0.75f)
        drawLine(
            color,
            center.polar(angle, radius + 4.dp.toPx()),
            center.polar(angle, radius + 11.dp.toPx()),
            2.dp.toPx(),
        )
        drawCenteredText(
            textMeasurer,
            if (i == 0) labels.off else "$i",
            center.polar(angle, radius + (if (i == 0) 30.dp else 26.dp).toPx()),
            if (i == 0) 17.sp else 23.sp,
            color,
        )
    }
    drawCircle(
        Brush.radialGradient(
            listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent),
            center = center + Offset(0f, 6.dp.toPx()),
            radius = radius * 1.25f,
        ),
        radius * 1.25f,
        center + Offset(0f, 6.dp.toPx()),
    )
    drawCircle(
        Brush.linearGradient(
            listOf(Color(0xFF3B3A38), Color(0xFF0C0C0B)),
            center - Offset(radius, radius),
            center + Offset(radius, radius),
        ),
        radius,
        center,
    )
    // Ridges around it turn with the knob
    val turn = knobAngle(position)
    for (i in 0 until 36) {
        val angle = turn + i * 10f
        drawLine(
            Color.Black.copy(alpha = 0.65f),
            center.polar(angle, radius * 0.86f),
            center.polar(angle, radius),
            1.4.dp.toPx(),
        )
    }
    drawCircle(
        Brush.linearGradient(
            listOf(Color(0xFF5A5854), Color(0xFF1B1A19)),
            center - Offset(radius, radius) * 0.6f,
            center + Offset(radius, radius) * 0.6f,
        ),
        radius * 0.74f,
        center,
    )
    drawCircle(
        Brush.radialGradient(
            listOf(Color(0xFF34322F), Color(0xFF22211F)),
            center = center,
            radius = radius * 0.68f,
        ),
        radius * 0.68f,
        center,
    )
    drawLine(
        Color(0xFFF4ECD8),
        center.polar(turn, radius * 0.25f),
        center.polar(turn, radius * 0.92f),
        3.5.dp.toPx(),
        StrokeCap.Round,
    )
}

private fun DrawScope.drawLamp(lamp: Float) {
    val center = Offset(size.width - 34.dp.toPx(), 34.dp.toPx())
    val radius = 7.dp.toPx()
    if (lamp > 0f) {
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0xFFFF4A2E).copy(alpha = 0.55f * lamp), Color.Transparent),
                center = center,
                radius = radius * 3.2f,
            ),
            radius * 3.2f,
            center,
        )
    }
    drawCircle(Color(0xFF9A968A), radius * 1.3f, center)
    drawCircle(
        Brush.radialGradient(
            listOf(
                lerpColor(Color(0xFF7A2A20), Color(0xFFFFB199), lamp),
                lerpColor(Color(0xFF3A0F0A), Color(0xFFE02A12), lamp),
            ),
            center = center - Offset(radius * 0.3f, radius * 0.3f),
            radius = radius,
        ),
        radius,
        center,
    )
}

private fun DrawScope.drawLegend(
    textMeasurer: TextMeasurer,
    labels: PanelLabels,
    unavailable: Boolean,
) {
    val x = controlsCenterX()
    drawCenteredText(textMeasurer, labels.title, Offset(x - 16.dp.toPx(), 34.dp.toPx()), 18.sp, Engraved, spacing = 2.sp)
    val y = size.height - 26.dp.toPx()
    if (unavailable) {
        drawCenteredText(
            textMeasurer,
            labels.unavailable,
            Offset(x, y),
            14.sp,
            Color(0xFFFFC65C),
            maxWidth = 230.dp.toPx(),
        )
        return
    }
    val line = 14.dp.toPx()
    listOf(
        Triple(x - 62.dp.toPx(), labels.before, RedInk),
        Triple(x + 62.dp.toPx(), labels.after, Color.Black),
    ).forEach { (center, label, color) ->
        drawLine(
            Engraved,
            Offset(center - line / 2 - 1.dp.toPx(), y - 9.dp.toPx()),
            Offset(center + line / 2 + 1.dp.toPx(), y - 9.dp.toPx()),
            4.dp.toPx(),
        )
        drawLine(
            color,
            Offset(center - line / 2, y - 9.dp.toPx()),
            Offset(center + line / 2, y - 9.dp.toPx()),
            2.2.dp.toPx(),
        )
        drawCenteredText(textMeasurer, label, Offset(center, y + 4.dp.toPx()), 15.sp, Engraved, spacing = 1.sp)
    }
}

private fun DrawScope.drawCenteredText(
    textMeasurer: TextMeasurer,
    text: String,
    center: Offset,
    size: TextUnit,
    color: Color,
    spacing: TextUnit = TextUnit.Unspecified,
    family: FontFamily = FontFamily.SansSerif,
    rotation: Float = 0f,
    maxWidth: Float? = null,
) {
    val layout =
        textMeasurer.measure(
            text,
            TextStyle(
                color = color,
                fontSize = size,
                fontWeight = FontWeight.Bold,
                fontFamily = family,
                letterSpacing = spacing,
                textAlign = TextAlign.Center,
            ),
            softWrap = maxWidth != null,
            constraints = maxWidth?.let { Constraints(maxWidth = it.toInt()) } ?: Constraints(),
        )
    rotate(rotation, center) {
        drawText(
            layout,
            topLeft = center - Offset(layout.size.width / 2f, layout.size.height / 2f),
        )
    }
}

@PreviewTvSpec
@Composable
private fun AudioBoostPanelPreview() {
    WholphinTheme {
        AudioBoostPanel(
            level = 2,
            meter = AudioBoostMeter(),
            audioDecoded = true,
            isPlaying = { true },
            onChangeLevel = {},
        )
    }
}
