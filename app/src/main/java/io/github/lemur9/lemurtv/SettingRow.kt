package io.github.lemur9.lemurtv

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*

@Composable
internal fun SettingRow(name: String, value: String = "", modifier: Modifier = Modifier,
                        section: Boolean = false, current: Boolean = false, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val ink = when {
        focused -> Night
        current -> Mint
        else -> Color.White
    }
    Row(modifier.fillMaxWidth().height(72.dp).onFocusChanged { focused = it.isFocused }
        .clip(RoundedCornerShape(14.dp)).background(when {
            focused -> Mint
            current -> Mint.copy(.1f)
            section -> Color.Transparent
            else -> Color.White.copy(.045f)
        }).clickable(onClick = onClick).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Label(name, 23, ink, focused || current, Modifier.weight(1f))
        if (!section) {
            Label(value, 21, if (focused) Night else Muted, modifier = Modifier.widthIn(max = 460.dp))
            Spacer(Modifier.width(20.dp))
            Label("›", 28, if (focused) Night else Muted)
        }
    }
}

@Composable
internal fun SettingInput(label: String, state: TextFieldState, secret: Boolean, fallback: String) {
    var editing by remember { mutableStateOf(false) }
    val value = when {
        state.text.isEmpty() -> fallback
        secret -> "已设置"
        else -> state.text.toString()
    }
    SettingRow(label.substringBefore(" ·"), value) { editing = true }
    if (editing) SettingEditor(label,state.text.toString(),secret,{ editing = false }) { value ->
        state.edit { replace(0,length,value) }
    }
}

@Composable
internal fun SettingEditor(label: String, initial: String, secret: Boolean, dismiss: () -> Unit, save: (String) -> Unit) {
    val density = LocalDensity.current
    val draft = remember { TextFieldState(initial) }
    val first = remember { FocusRequester() }
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalDensity provides density) {
            Column(Modifier.width(840.dp).background(Night, RoundedCornerShape(24.dp)).padding(48.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Label(label.substringBefore(" ·"), 32, bold = true)
                Label(label.substringAfter(" · ", "留空使用默认值"), 21, Muted)
                Field("留空使用默认值", draft, if (secret) KeyboardType.Password else KeyboardType.Text,
                    Modifier.focusRequester(first))
                Row {
                    Action("确定") {
                        save(draft.text.toString())
                        dismiss()
                    }
                    Action("取消") { dismiss() }
                }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
        }
    }
}
