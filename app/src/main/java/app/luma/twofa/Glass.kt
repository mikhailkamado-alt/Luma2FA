package app.luma.twofa

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalView
import android.view.HapticFeedbackConstants
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Bright = Color(0xFFF5F5F5)
internal val Quiet = Color(0xFFA0A0A0)
internal val Muted = Color(0xFF707070)
internal val Red = Color(0xFFFFA29E)
internal val Amber = Color(0xFFFFB45E)
internal val LumaCurve = CubicBezierEasing(.18f, .76f, .19f, 1f)

private val pressLight = Brush.verticalGradient(listOf(Color(0x1AFFFFFF), Color(0x06FFFFFF)))
private fun gradient(a: Long, b: Long, c: Long) = Brush.verticalGradient(listOf(Color(a), Color(b), Color(c)))
private val surface = gradient(0xFF131313, 0xFF0D0D0D, 0xFF0A0A0A)
private val button = gradient(0xFF191919, 0xFF141414, 0xFF101010)
private val primary = gradient(0xFF272727, 0xFF202020, 0xFF1A1A1A)
internal val Cut = Color(0x1AFFFFFF)

internal enum class Glass(val fill: Brush, val edge: Color) {
    CARD(surface, Color(0x22FFFFFF)),
    TRACK(surface, Color(0x22FFFFFF)),
    FIELD(surface, Color(0x22FFFFFF)),
    BUTTON(button, Color(0x26FFFFFF)),
    SELECTED(primary, Color(0x44FFFFFF)),
    FLOATING(primary, Color(0x44FFFFFF)),
    PRIMARY(primary, Color(0x44FFFFFF)),
    PANEL(surface, Color(0x22FFFFFF))
}

internal fun Modifier.glass(style: Glass, radius: Dp, topOnly: Boolean = false): Modifier {
    val shape = if (topOnly) RoundedCornerShape(topStart = radius, topEnd = radius)
        else RoundedCornerShape(radius)
    return this.background(style.fill, shape).border(.65.dp, style.edge, shape)
}

/**
 * Begin feedback at pointer down while Compose owns the actual click.
 * Observe down in the initial pass for instant feedback inside scroll containers.
 * Click, cancellation, focus and accessibility still belong to Compose.
 */
@Composable
internal fun Modifier.lumaAction(
    onClick: () -> Unit,
    radius: Dp = 16.dp,
    style: Glass? = null,
    enabled: Boolean = true,
    selectedTab: Boolean? = null,
    clickLabel: String? = null,
): Modifier {
    val view = LocalView.current
    val action = { if (clickLabel != "Копировать код") view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); onClick() }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    var touching by remember { mutableStateOf(false) }
    val down = enabled && (touching || pressed)
    val amount = animateFloatAsState(
        if (down) 1f else 0f, tween(if (down) 95 else 175, easing = LumaCurve), label = "press"
    )
    val tap = if (selectedTab != null) {
        Modifier.selectable(selectedTab, source, null, enabled, Role.Tab, action)
    } else {
        Modifier.clickable(source, null, enabled, clickLabel, Role.Button, action)
    }
    return this
        .graphicsLayer {
            val scale = 1f - .03f * amount.value
            scaleX = scale
            scaleY = scale
            alpha = if (enabled) 1f else .65f
        }
        .then(if (style != null) Modifier.glass(style, radius) else Modifier)
        .clip(RoundedCornerShape(radius))
        .drawWithContent {
            drawContent()
            val strength = amount.value
            if (strength > 0) drawRect(pressLight, alpha = strength)
        }
        .pointerInput(enabled) {
            if (enabled) awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                touching = true
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                    } while (event.changes.any { it.pressed } &&
                        event.changes.none { it.isConsumed && it.position != it.previousPosition })
                } finally {
                    touching = false
                }
            }
        }
        .then(tap)
}

@Composable
internal fun GlassButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    style: Glass = Glass.BUTTON, enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val save = style == Glass.PRIMARY
    val add = style == Glass.FLOATING
    Row(
        modifier.lumaAction(onClick, 30.dp, style, enabled)
            .heightIn(min = if (save || add) 56.dp else 48.dp)
            .padding(horizontal = if (add) 21.dp else 7.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(if (add) 10.dp else 6.dp))
        }
        Text(
            text, color = Bright, textAlign = TextAlign.Center,
            fontSize = 15.sp,
            lineHeight = (if (save || add) 24 else 19).sp,
            fontWeight = FontWeight.Medium
        )
    }
}

internal enum class Glyph { SETTINGS, EDIT, PLUS, CALENDAR, ARROW, CLEAR, PIN, BACK, MORE, CATEGORY, NOTE, PRIORITY, BELL, REPEAT, TRASH, CHECK, CLOCK, LEFT, UP, DOWN }

@Composable
internal fun Symbol(glyph: Glyph, side: Dp, color: Color = Bright) {
    Canvas(Modifier.size(side)) {
        val u = size.width / 24f
        fun line(x: Int, y: Int, endX: Int, endY: Int, width: Float = 1.8f) =
            drawLine(color, Offset(u*x, u*y), Offset(u*endX, u*endY), u*width, StrokeCap.Round)
        when (glyph) {
            Glyph.SETTINGS -> {
                drawCircle(color, 6.5f*u, style = Stroke(1.7f*u))
                drawCircle(color, 2.4f*u, style = Stroke(1.6f*u))
                for (i in 0..7) {
                    val a = i * Math.PI / 4
                    drawLine(color, Offset((12+7*kotlin.math.cos(a)).toFloat()*u, (12+7*kotlin.math.sin(a)).toFloat()*u), Offset((12+10*kotlin.math.cos(a)).toFloat()*u, (12+10*kotlin.math.sin(a)).toFloat()*u), 1.8f*u, StrokeCap.Round)
                }
            }
            Glyph.PIN -> {
                line(10,2,21,8); line(12,4,8,10); line(8,10,3,11)
                line(3,11,16,19); line(16,19,15,14); line(15,14,19,7); line(9,15,5,22)
            }
            Glyph.MORE -> for (i in 0..2) drawCircle(color, 2*u, Offset(12*u, (5+7*i)*u))
            Glyph.LEFT -> { line(15,5,8,12); line(8,12,15,19) }
            Glyph.UP -> { line(5,15,12,8); line(12,8,19,15) }
            Glyph.DOWN -> { line(5,9,12,16); line(12,16,19,9) }
            Glyph.BACK -> { line(3,12,21,12); line(3,12,11,4); line(3,12,11,20) }
            Glyph.CHECK -> { line(4,12,9,17,2.2f); line(9,17,20,6,2.2f) }
            Glyph.CATEGORY -> {
                line(2,7,12,2); line(12,2,22,7)
                for (i in 7..17 step 5) { line(2,i,12,i+5); line(12,i+5,22,i) }
            }
            Glyph.EDIT -> {
                line(4, 16, 16, 4); line(16, 4, 20, 8)
                line(20, 8, 8, 20); line(8, 20, 3, 21); line(3, 21, 4, 16)
                line(13, 7, 17, 11)
            }
            Glyph.NOTE -> {
                drawRoundRect(color, Offset(3*u,2*u), Size(18*u,20*u), CornerRadius(3*u), style = Stroke(1.7f*u))
                line(7,7,17,7); line(7,12,17,12); line(7,17,12,17)
            }
            Glyph.CLOCK, Glyph.PRIORITY -> {
                drawCircle(color, 10*u, style = Stroke(1.8f*u))
                if (glyph == Glyph.CLOCK) { line(12,5,12,12); line(12,12,16,14) }
                else { line(12,6,12,13,2.1f); drawCircle(color, 1.3f*u, Offset(12*u,17*u)) }
            }
            Glyph.BELL -> {
                drawArc(color,180f,180f,false,Offset(5*u,4*u),Size(14*u,14*u),style=Stroke(1.8f*u))
                line(12,2,12,4); line(5,11,5,15); line(19,11,19,15)
                line(5,15,3,18); line(3,18,21,18); line(19,15,21,18); line(10,21,14,21)
            }
            Glyph.REPEAT -> {
                line(3,12,3,6); line(3,6,21,6); line(17,2,21,6); line(21,6,17,10)
                line(21,12,21,18); line(21,18,3,18); line(7,14,3,18); line(3,18,7,22)
            }
            Glyph.TRASH -> {
                line(3,6,21,6); line(9,3,15,3); line(5,6,6,21); line(6,21,18,21)
                line(18,21,19,6); line(10,10,10,17); line(14,10,14,17)
            }
            Glyph.PLUS -> {
                line(2, 12, 22, 12, 2f)
                line(12, 2, 12, 22, 2f)
            }
            Glyph.CALENDAR -> {
                drawRoundRect(color, Offset(2.5f*u, 4.5f*u), Size(19*u, 17*u),
                    CornerRadius(3*u), style = Stroke(1.7f*u))
                line(7, 2, 7, 7)
                line(17, 2, 17, 7)
                line(3, 10, 21, 10)
            }
            Glyph.ARROW -> {
                line(9, 5, 16, 12, 2.2f)
                line(16, 12, 9, 19, 2.2f)
            }
            Glyph.CLEAR -> {
                drawCircle(color, style = Stroke(1.6f*u))
                line(8, 8, 16, 16)
                line(8, 16, 16, 8)
            }
        }
    }
}


@Composable
internal fun Modifier.lumaAppear(): Modifier {
    var visible by remember { mutableStateOf(false) }
    val progress = animateFloatAsState(if (visible) 1f else 0f, tween(220, easing = LumaCurve), label = "appear")
    LaunchedEffect(Unit) { visible = true }
    return graphicsLayer { alpha = .2f + .8f * progress.value; translationY = 10.dp.toPx() * (1f - progress.value) }
}
