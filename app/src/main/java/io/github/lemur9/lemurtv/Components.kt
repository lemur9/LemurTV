package io.github.lemur9.lemurtv

import androidx.compose.animation.core.animateFloatAsState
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
    selected: Boolean = false, keycap: Boolean = false, onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(13.dp)
    Box(
        modifier.onFocusChanged { focused = it.isFocused }
            .border(3.dp, if (focused) Color(0xffd4fff8) else Color.Transparent, RoundedCornerShape(20.dp))
            .padding(7.dp).clip(shape)
            .background(when {
                focused -> Mint
                keycap -> Color(0xff202931)
                compact -> Color.Transparent
                else -> Color.White.copy(alpha = .12f)
            })
            .clickable(onClick = onClick)
            .height(if (compact) 54.dp else 65.dp)
            .padding(horizontal = if (compact) 14.dp else 28.dp),
        contentAlignment = Alignment.Center
    ) {
        Label(label, if (compact) 24 else 23, when {
            focused -> Night
            selected -> Mint
            else -> Color(0xffedf3f5)
        }, focused || selected || !compact)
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
internal fun FilmCard(film: Film, resume: Boolean, modifier: Modifier, open: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val zoom by animateFloatAsState(if (focused) 1.04f else 1f)
    Column(
        modifier.width(270.dp).graphicsLayer { scaleX = zoom; scaleY = zoom }
            .onFocusChanged { focused = it.isFocused }.clickable(onClick = open)
    ) {
        val shape = RoundedCornerShape(14.dp)
        Box(Modifier.fillMaxWidth().height(150.dp).clip(shape)
            .border(4.dp, if (focused) Mint else Color.Transparent, shape)) {
            Artwork(film, Modifier.fillMaxSize())
            if (resume) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(6.dp).background(Color.White.copy(.32f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(film.progress).background(Mint))
                }
            }
        }
        Spacer(Modifier.height(13.dp))
        Label(film.name, 23, if (focused) Mint else Color.White, true)
        Spacer(Modifier.height(6.dp))
        Label(if (film.resultHint.isNotBlank()) film.resultHint else if (resume) film.watched else if (film.rating.isBlank()) film.info else "★ ${film.rating}   ${film.info.substringBefore("    ·")}", 20, Muted)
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
