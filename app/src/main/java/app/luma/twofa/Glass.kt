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

internal val Bright = Color(0xFFF7F7F9)
internal val Quiet = Color(0xFFB6B6BE)
internal val Red = Color(0xFFFFA29E)
internal val Amber = Color(0xFFFFCE7A)
internal val LumaCurve = CubicBezierEasing(.18f, .76f, .19f, 1f)

private val faintEdge = Brush.verticalGradient(
    0f to Color(0x55FFFFFF), .32f to Color(0x24FFFFFF),
    .8f to Color(0x2AFFFFFF), 1f to Color(0x40FFFFFF)
)
private val pressLight = Brush.verticalGradient(listOf(Color(0x24FFFFFF), Color(0x08FFFFFF)))
private val brightEdge = Brush.verticalGradient(
    0f to Color(0xB0FFFFFF), .24f to Color(0x47FFFFFF),
    .82f to Color(0x3DFFFFFF), 1f to Color(0x71FFFFFF)
)

internal enum class Glass(val fill: Brush, val edge: Brush = faintEdge) {
    CARD(Brush.verticalGradient(0f to Color(0xFF191919), .22f to Color(0xFF0D0D0D),
        .7f to Color(0xFF080808), 1f to Color(0xFF0E0E0E))),
    HIGH_PRIORITY(Brush.verticalGradient(0f to Color(0xFF44262E), .22f to Color(0xFF2D131C),
        .72f to Color(0xFF200E15), 1f to Color(0xFF271019)),
        Brush.verticalGradient(listOf(Color(0xA6BC858F), Color(0x666B3845)))),
    LOW_PRIORITY(Brush.verticalGradient(0f to Color(0xFF263F34), .22f to Color(0xFF14291F),
        .72f to Color(0xFF0D1D16), 1f to Color(0xFF10241A)),
        Brush.verticalGradient(listOf(Color(0xA68BAF9D), Color(0x66507562)))),
    TRACK(Brush.verticalGradient(listOf(Color(0xFF111112), Color(0xFF060606)))),
    FIELD(Brush.verticalGradient(listOf(Color(0xFF202021), Color(0xFF161617)))),
    BUTTON(Brush.verticalGradient(0f to Color(0xFF353537), .24f to Color(0xFF242426),
        1f to Color(0xFF171719))),
    SELECTED(Brush.verticalGradient(0f to Color(0xFF616164), .2f to Color(0xFF444447),
        .8f to Color(0xFF2D2D30), 1f to Color(0xFF37373A)), brightEdge),
    FLOATING(Brush.verticalGradient(0f to Color(0xFF565659), .15f to Color(0xFF38383A),
        .65f to Color(0xFF171719), 1f to Color(0xFF232326)), brightEdge),
    SILVER(Brush.verticalGradient(0f to Color.White, .3f to Color(0xFFE9E9EB),
        .85f to Color(0xFFC9C9CD), 1f to Color(0xFFD8D8DB)), brightEdge),
    PANEL(Brush.verticalGradient(0f to Color(0xFF212122), .08f to Color(0xFF111112),
        .35f to Color(0xFF0C0C0C), 1f to Color(0xFF0C0C0C)), brightEdge)
}

internal fun Modifier.glass(style: Glass, radius: Dp, topOnly: Boolean = false): Modifier {
    val shape = if (topOnly) RoundedCornerShape(topStart = radius, topEnd = radius)
        else RoundedCornerShape(radius)
    return this.background(style.fill, shape).border(.64.dp, style.edge, shape)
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
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    var touching by remember { mutableStateOf(false) }
    val down = enabled && (touching || pressed)
    val amount = animateFloatAsState(
        if (down) 1f else 0f, tween(if (down) 90 else 180, easing = LumaCurve), label = "press"
    )
    val tap = if (selectedTab != null) {
        Modifier.selectable(selectedTab, source, null, enabled, Role.Tab, onClick)
    } else {
        Modifier.clickable(source, null, enabled, clickLabel, Role.Button, onClick)
    }
    return this
        .graphicsLayer {
            val scale = 1f - .025f * amount.value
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
    val save = style == Glass.SILVER
    val add = style == Glass.FLOATING
    Row(
        modifier.lumaAction(onClick, if (add) 40.dp else 16.dp, style, enabled)
            .heightIn(min = if (save || add) 56.dp else 48.dp)
            .padding(horizontal = if (add) 21.dp else 7.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(if (add) 10.dp else 6.dp))
        }
        Text(
            text, color = if (save) Color.Black else Bright, textAlign = TextAlign.Center,
            fontSize = (if (save) 19 else if (add) 17 else 14).sp,
            lineHeight = (if (save || add) 24 else 19).sp,
            fontWeight = if (save || add) FontWeight.SemiBold else FontWeight.Medium
        )
    }
}

internal enum class Glyph { PLUS, CALENDAR, ARROW, CLEAR, PIN, BACK, MORE, CATEGORY, NOTE, PRIORITY, BELL, REPEAT, TRASH, CHECK, CLOCK, LEFT, UP, DOWN }

@Composable
internal fun Symbol(glyph: Glyph, side: Dp, color: Color = Bright) {
    Canvas(Modifier.size(side)) {
        val u = size.width / 24f
        fun line(x: Int, y: Int, endX: Int, endY: Int, width: Float = 1.8f) =
            drawLine(color, Offset(u*x, u*y), Offset(u*endX, u*endY), u*width, StrokeCap.Round)
        when (glyph) {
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
