package io.github.lemur9.lemurtv

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable
private fun SignalIcon(size: Int) {
    Canvas(Modifier.size(size.dp).background(Mint.copy(.09f), CircleShape)) {
        val w = this.size.width
        val line = w * .036f
        drawArc(Mint, 220f, 100f, false, Offset(w*.2f, w*.3f),
            androidx.compose.ui.geometry.Size(w*.6f,w*.6f), style = Stroke(line))
        drawArc(Mint, 220f, 100f, false, Offset(w*.31f, w*.41f),
            androidx.compose.ui.geometry.Size(w*.38f,w*.38f), style = Stroke(line))
        drawCircle(Mint, w*.041f, Offset(w*.5f,w*.64f))
        drawLine(Night, Offset(w*.28f,w*.28f), Offset(w*.71f,w*.71f), line*2.6f)
        drawLine(Mint, Offset(w*.28f,w*.28f), Offset(w*.71f,w*.71f), line)
    }
}

@Composable
internal fun LoadFailure(title: String, action: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().height(420.dp)
        .background(Brush.radialGradient(listOf(Mint.copy(.055f), Night), radius = 540f)),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        SignalIcon(82)
        Spacer(Modifier.height(23.dp))
        Label(title, 30, bold = true)
        Spacer(Modifier.height(20.dp))
        action()
    }
}

@Composable
internal fun FailureNotice(message: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Row(modifier.background(androidx.compose.ui.graphics.Color(0xff14212a), RoundedCornerShape(18.dp))
        .padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp)) {
        SignalIcon(42)
        Label(message, 22, modifier = Modifier.weight(1f, fill = false))
        action?.invoke()
    }
}
