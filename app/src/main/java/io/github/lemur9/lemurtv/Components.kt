package io.github.lemur9.lemurtv

import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.tv.material3.Text

internal val Night = Color(0xff090f15)
internal val Mint = Color(0xff53efd3)
internal val Muted = Color(0xffaab7c3)

@Composable
internal fun Label(
    text: String, size: Int, color: Color = Color.White, bold: Boolean = false,
    modifier: Modifier = Modifier
) = Text(
    text, modifier, color = color, fontSize = size.sp, lineHeight = (size * 1.32).sp,
    fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
    maxLines = 1, overflow = TextOverflow.Ellipsis
)

@Composable
internal fun LoadingRing(modifier: Modifier, color: Color, trackColor: Color = color) {
    val rotation = rememberInfiniteTransition(label = "buffer").animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(950, easing = LinearEasing)), label = "angle"
    )
    Canvas(modifier) {
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(trackColor.copy(.24f), style = stroke)
        drawArc(color, rotation.value, 105f, false, style = stroke)
    }
}

@Composable
internal fun Action(
    label: String, modifier: Modifier = Modifier, compact: Boolean = false,
    selected: Boolean = false, keycap: Boolean = false, watched: Boolean = false, finished: Boolean = false,
    loading: Boolean = false, onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale = animateFloatAsState(if (focused) 1.045f else 1f, tween(130), label = "buttonFocus")
    val shape = RoundedCornerShape(if (keycap) 13.dp else 17.dp)
    Box(
        modifier.onFocusChanged { focused = it.isFocused }
            .padding(7.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }.clip(shape)
            .background(when {
                focused -> Mint
                selected && keycap -> Mint.copy(.16f)
                selected && compact -> Mint.copy(.10f)
                keycap -> Color(0xff192630)
                compact -> Color.Transparent
                else -> Color.White.copy(alpha = .12f)
            })
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .height(if (compact) 54.dp else 65.dp)
            .padding(horizontal = if (compact) 14.dp else 28.dp),
        contentAlignment = Alignment.Center
    ) {
        val textColor = when {
            focused -> Night
            selected -> Mint
            else -> Color(0xffedf3f5)
        }
        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LoadingRing(Modifier.size(20.dp), if (focused) Night else Mint)
                Label(label, 23, textColor, bold = true)
            }
        } else Label(label, if (compact) 24 else 23, textColor, focused || selected || !compact)
        if (watched) WatchedDot(Modifier.align(Alignment.TopEnd).offset(x = 6.dp, y = 7.dp), finished)
    }
}

@Composable
internal fun WatchedDot(modifier: Modifier, finished: Boolean) {
    Box(modifier.size(11.dp).background(Night, androidx.compose.foundation.shape.CircleShape)
        .padding(1.5.dp).background(Color(0xff52ff99), androidx.compose.foundation.shape.CircleShape)) {
        if (!finished) Box(Modifier.fillMaxSize().padding(2.dp).background(Night, androidx.compose.foundation.shape.CircleShape))
    }
}

@Composable
internal fun Artwork(film: Film, modifier: Modifier) {
    film.poster?.let { Poster(it, modifier) }
}

@Composable
internal fun RatingBadge(rating: String, modifier: Modifier) {
    if ((rating.toDoubleOrNull() ?: 0.0) <= 0) return
    Label("★ $rating", 18, Color(0xffffdc87), true, modifier.padding(10.dp)
        .background(Night.copy(.86f), RoundedCornerShape(8.dp)).padding(9.dp, 4.dp))
}

@Composable
internal fun FilmCard(film: Film, resume: Boolean, modifier: Modifier, rowFocus: Boolean? = null,
                      overlay: (@Composable () -> Unit)? = null, open: () -> Unit) {
    var ownFocus by remember { mutableStateOf(false) }
    val focused = rowFocus ?: ownFocus
    val zoom = animateFloatAsState(if (focused) 1.035f else 1f, tween(135), label = "cardFocus")
    Column(
        modifier.width(270.dp).graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }
            .onFocusChanged { ownFocus = it.isFocused }.clickable(remember { MutableInteractionSource() }, indication = null, onClick = open)
    ) {
        val shape = RoundedCornerShape(14.dp)
        Box(Modifier.fillMaxWidth().height(150.dp).clip(shape)
            .border(3.dp, if (focused) Mint else Color.Transparent, shape)) {
            Artwork(film, Modifier.fillMaxSize())
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                .48f to Color.Transparent, 1f to Color.Black.copy(if (resume) .68f else .38f))))
            if (!resume) RatingBadge(film.rating, Modifier.align(Alignment.TopEnd))
            if (resume) {
                Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 13.dp, vertical = 11.dp)
                    .fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(.34f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(film.progress.coerceIn(0f, 1f)).background(Mint))
                }
            }
            overlay?.invoke()
        }
        Spacer(Modifier.height(13.dp))
        Label(film.name, 24, if (focused) Mint else Color.White, true)
        Spacer(Modifier.height(6.dp))
        Label(if (film.resultHint.isNotBlank()) film.resultHint else if (resume) film.watched else film.info, 20, Muted)
    }
}

@Composable
internal fun ShelfTitle(text: String, size: Int = 30) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(5.dp, 24.dp).background(Mint, RoundedCornerShape(4.dp)))
        Spacer(Modifier.width(15.dp))
        Label(text, size, bold = true)
    }
}

@Composable
internal fun EmptyState(message: String) {
    Box(Modifier.fillMaxWidth().height(260.dp).background(Color(0xff121d26), RoundedCornerShape(20.dp)),
        contentAlignment = Alignment.Center) {
        Label(message, 26, Muted)
    }
}

private val surface = Color(0xff16232d)

@Composable
internal fun Chip(text: String, focused: Boolean, selected: Boolean, modifier: Modifier = Modifier,
                  marquee: Boolean = false, icon: (@Composable (Color) -> Unit)? = null) {
    Box(modifier.height(50.dp).background(when {
        focused -> Mint
        selected -> Mint.copy(.13f)
        else -> surface
    },RoundedCornerShape(13.dp)).padding(horizontal=20.dp),contentAlignment=Alignment.Center) {
        val ink = if (focused) Night else if (selected) Mint else Color.White
        if (icon != null) Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            icon(ink)
            Label(text, 22, ink, focused || selected)
        } else Label(text, 22, ink, focused || selected,
            if (marquee && focused) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier)
    }
}

@Composable
internal fun ChipButton(text: String, modifier: Modifier = Modifier, marquee: Boolean = false,
                        icon: (@Composable (Color) -> Unit)? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Chip(text, focused, false, modifier.onFocusChanged { focused = it.isFocused }
        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick), marquee, icon)
}
