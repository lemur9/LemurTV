package io.github.lemur9.lemurtv

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.tv.material3.Text
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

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
internal fun Action(
    label: String, modifier: Modifier = Modifier, compact: Boolean = false,
    selected: Boolean = false, keycap: Boolean = false, watched: Boolean = false, finished: Boolean = false, onClick: () -> Unit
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
        Label(label, if (compact) 24 else 23, when {
            focused -> Night
            selected -> Mint
            else -> Color(0xffedf3f5)
        }, focused || selected || !compact)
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

// The six preview frames share one decoded bitmap. Draw only the selected cell.
@Composable
internal fun Artwork(film: Film, modifier: Modifier) {
    if (film.poster != null) {
        Poster(film.poster, modifier)
        return
    }
    val images = LocalArt.current ?: return
    val cover = if (film.tile < 0) images.hero else images.frames
    if (film.tile < 0) {
        Image(cover, null, modifier, contentScale = ContentScale.Crop, alignment = androidx.compose.ui.BiasAlignment(0f, -.28f))
        return
    }
    Canvas(modifier) {
        val w = cover.width / 2
        val h = cover.height / 3
        val scale = max(size.width / w, size.height / h)
        val sw = (size.width / scale).roundToInt()
        val sh = (size.height / scale).roundToInt()
        drawImage(
            cover, IntOffset(film.tile % 2 * w + (w - sw) / 2, film.tile / 2 * h + (h - sh) / 2),
            IntSize(sw, sh), IntOffset.Zero, IntSize(size.width.roundToInt(), size.height.roundToInt())
        )
    }
}

@Composable
internal fun RatingBadge(rating: String, modifier: Modifier) {
    if ((rating.toDoubleOrNull() ?: 0.0) <= 0) return
    Label("★ $rating", 18, Color(0xffffdc87), true, modifier.padding(10.dp)
        .background(Night.copy(.86f), RoundedCornerShape(8.dp)).padding(9.dp, 4.dp))
}

@Composable
internal fun FilmCard(film: Film, resume: Boolean, modifier: Modifier, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val zoom = animateFloatAsState(if (focused) 1.035f else 1f, tween(135), label = "cardFocus")
    Column(
        modifier.width(270.dp).graphicsLayer { scaleX = zoom.value; scaleY = zoom.value }
            .onFocusChanged { focused = it.isFocused }.clickable(remember { MutableInteractionSource() }, indication = null, onClick = open)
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

private data class PreviewArt(val hero: ImageBitmap, val frames: ImageBitmap)
private val LocalArt = staticCompositionLocalOf<PreviewArt?> { null }

@Composable
internal fun WithPreviewArt(content: @Composable () -> Unit) {
    val resources = LocalContext.current.resources
    val art by produceState<PreviewArt?>(null, resources) {
        value = withContext(Dispatchers.IO) {
            fun load(id: Int) = android.graphics.BitmapFactory.decodeResource(resources, id).asImageBitmap()
            PreviewArt(load(R.drawable.hero), load(R.drawable.stills))
        }
    }
    if (art == null) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Image(androidx.compose.ui.res.painterResource(R.drawable.lemur), null, Modifier.width(160.dp))
            Label("LemurTV", 50, Mint, true)
        }
    } else {
        CompositionLocalProvider(LocalArt provides art, content = content)
    }
}

private val surface = Color(0xff16232d)

@Composable
internal fun Chip(text: String, focused: Boolean, selected: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.height(50.dp).background(when {
        focused -> Mint
        selected -> Mint.copy(.13f)
        else -> surface
    },RoundedCornerShape(13.dp)).padding(horizontal=20.dp),contentAlignment=Alignment.Center) {
        Label(text,22,if (focused) Night else if (selected) Mint else Color.White,focused || selected)
    }
}

@Composable
internal fun ChipButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Chip(text, focused, false, modifier.onFocusChanged { focused = it.isFocused }
        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick))
}
