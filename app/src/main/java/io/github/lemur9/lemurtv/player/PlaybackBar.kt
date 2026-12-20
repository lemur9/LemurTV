package io.github.lemur9.lemurtv.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.animation.core.*
import androidx.compose.ui.semantics.*
import kotlinx.coroutines.delay
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.*
import io.github.lemur9.lemurtv.data.*

@Composable
internal fun PlaybackBar(p: Playback, commands: List<String>, seeking: Boolean, comments: Boolean) {
    val film = p.source.film
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(
        0f to Color.Black.copy(.8f), .23f to Color.Transparent,
        .55f to Color.Transparent, 1f to Color.Black.copy(.96f)
    )).padding(74.dp, 50.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(film.name.withoutYear(film.year()), 38, bold = true, modifier = Modifier.widthIn(max = 860.dp))
            Spacer(Modifier.width(24.dp))
            Label(p.source.episodes[p.episode - 1], 25, Color.White.copy(.82f), modifier = Modifier.weight(1f))
            Label(p.source.name, 22, Color.White.copy(.76f), modifier = Modifier.widthIn(max = 310.dp))
        }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(clock(p.position), 25, bold = true)
            if (p.duration > 0) Label("   /   ${clock(p.duration)}", 22, Color.White.copy(.7f))
            if (p.loading && p.error.isEmpty()) BufferIndicator(Modifier.padding(start = 18.dp))
            Spacer(Modifier.weight(1f))
            Label(if (seeking) "←   10 秒   →" else p.syncStatus, 20, Color.White.copy(.73f))
        }
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val width = if (seeking) 8.dp.toPx() else 5.dp.toPx()
            fun line(end: Float, color: Color) {
                drawLine(color, Offset(0f,center.y), Offset(end,center.y), width, StrokeCap.Round)
            }
            line(size.width,Color.White.copy(.23f))
            if (p.duration > 0) {
                val x = size.width * (p.position.toFloat()/p.duration).coerceIn(0f,1f)
                line(size.width * (p.buffered.toFloat()/p.duration).coerceIn(0f,1f),Color.White.copy(.35f))
                line(x,Mint)
                drawCircle(if (seeking) Color.White else Mint, if (seeking) 13.dp.toPx() else 8.dp.toPx(), Offset(x,center.y))
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            commands.forEachIndexed { index, title ->
                if (title == "选集") Spacer(Modifier.weight(1f))
                val active = !seeking && p.selected == index
                val ink = if (active) Night else Color.White
                Row(Modifier.height(68.dp).background(if (active) Mint else Color.Transparent, CircleShape)
                    .padding(horizontal = if (commands.size > 7) 16.dp else 26.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (index == 0 || title == "下一集") {
                        Canvas(Modifier.size(24.dp)) {
                            val u = size.width / 24
                            if (title == "暂停") {
                                for (x in listOf(6f,18f)) drawLine(ink, Offset(x*u,2*u),Offset(x*u,22*u),6*u)
                            } else {
                                drawPath(Path().apply { moveTo(3*u,u); lineTo(20*u,12*u); lineTo(3*u,23*u); close() },ink)
                                if (title == "下一集") drawLine(ink,Offset(21*u,u),Offset(21*u,23*u),3*u)
                            }
                        }
                        Spacer(Modifier.width(13.dp))
                    }
                    Label(title,25,ink,active)
                    if (title == "弹幕" && comments) {
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.size(9.dp).background(if (active) Night else Mint,CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
internal fun BufferIndicator(modifier: Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(450)
        visible = true
    }
    if (!visible) return
    val rotation = rememberInfiniteTransition(label = "buffer").animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(950, easing = LinearEasing)), label = "angle"
    )
    Canvas(modifier.size(24.dp).semantics { contentDescription = "视频缓冲中" }) {
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(Color.White.copy(.24f), style = stroke)
        drawArc(Mint, rotation.value, 105f, false, style = stroke)
    }
}
