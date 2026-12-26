package io.github.lemur9.lemurtv

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay

private const val EXIT_WINDOW_MS = 500L

@Composable
internal fun AppExitGuard(content: @Composable () -> Unit) {
    val activity = LocalContext.current as ComponentActivity
    var started by remember { mutableLongStateOf(-1L) }
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) started = -1L
        }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(started) {
        if (started >= 0) {
            delay(EXIT_WINDOW_MS)
            started = -1L
        }
    }
    // Register first so child screens and dialogs consume Back before the exit guard.
    BackHandler {
        val now = SystemClock.uptimeMillis()
        if (started >= 0 && now - started in 0L..EXIT_WINDOW_MS) {
            started = -1L
            activity.finish()
        } else started = now
    }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown && it.key != Key.Back) started = -1L
        false
    }) {
        content()
        if (started >= 0) {
            Label("再按一次返回键退出 LemurTV", 21, modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = 68.dp).background(Color.Black.copy(.82f), CircleShape)
                .padding(horizontal = 22.dp, vertical = 10.dp))
        }
    }
}
