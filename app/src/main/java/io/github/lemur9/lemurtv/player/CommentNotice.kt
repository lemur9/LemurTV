package io.github.lemur9.lemurtv.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.lemur9.lemurtv.Mint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text

@Composable
internal fun CommentNotice(text: String, modifier: Modifier) {
    val opacity = remember { Animatable(0f) }
    var displayed by remember { mutableStateOf("") }
    LaunchedEffect(text) {
        if (displayed.isNotEmpty() && displayed != text) {
            opacity.animateTo(0f, tween(if (text.isEmpty()) 360 else 160))
        }
        displayed = text
        if (text.isNotEmpty()) opacity.animateTo(1f, tween(260))
    }
    if (displayed.isEmpty()) return
    Text(
        text = displayed,
        color = Color(0xff07362c),
        fontSize = 25.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 34.sp,
        letterSpacing = .5.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.graphicsLayer { alpha = opacity.value }
            .widthIn(max = 510.dp)
            .background(Mint, RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp))
            .padding(start = 26.dp, end = 46.dp, top = 15.dp, bottom = 15.dp)
    )
}
