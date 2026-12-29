package io.github.lemur9.lemurtv

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*

@Composable
internal fun SettingRow(
    name: String, value: String = "", modifier: Modifier = Modifier,
    section: Boolean = false, current: Boolean = false, opensEditor: Boolean = false,
    confirmingLogout: Boolean = false, adjust: ((Int) -> Unit)? = null, onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val ink = when {
        confirmingLogout -> Color.White
        focused -> Night
        current -> Mint
        else -> Color.White
    }
    // Only rows that consume horizontal keys advertise them.
    val controls = if (adjust == null) modifier else modifier.onPreviewKeyEvent { event ->
        val delta = when (event.key) {
            Key.DirectionLeft -> -1
            Key.DirectionRight -> 1
            else -> return@onPreviewKeyEvent false
        }
        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) adjust(delta)
        true
    }
    Row(controls.fillMaxWidth().height(if (section) 57.dp else 76.dp).onFocusChanged { focused = it.isFocused }
        .clip(RoundedCornerShape(14.dp)).background(when {
            confirmingLogout -> Color(0xffbd3441)
            focused -> Mint
            current -> Mint.copy(.1f)
            section -> Color.Transparent
            else -> Color.White.copy(.038f)
        }).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onClick).padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Label(name, 23, ink, focused || current, Modifier.weight(1f))
        if (!section && value.isNotBlank()) {
            val text = if (focused && adjust != null) "‹   $value   ›" else value
            Label(text, 21, if (focused) ink else if (opensEditor) Muted else Mint,
                modifier = Modifier.widthIn(max = if (opensEditor) 460.dp else 670.dp))
        }
        if (opensEditor) {
            Spacer(Modifier.width(20.dp))
            Label("›", 28, if (focused) ink else Muted)
        }
    }
}

@Composable
internal fun SettingInput(label: String, state: TextFieldState, secret: Boolean, fallback: String, numeric: Boolean = false, validate: (String) -> String?, changed: (String) -> Unit) {
    var editing by remember { mutableStateOf(false) }
    val value = when {
        state.text.isEmpty() -> fallback
        secret -> "已设置"
        else -> state.text.toString()
    }
    SettingRow(label.substringBefore(" ·"), if (numeric && !label.contains("季")) "$value 秒" else value,
        opensEditor = true) { editing = true }
    if (editing) SettingEditor(label,state.text.toString(),secret,{ editing = false }, numeric, validate) { value ->
        changed(value)
    }
}

@Composable
internal fun SettingEditor(label: String, initial: String, secret: Boolean, dismiss: () -> Unit, numeric: Boolean = false, validate: (String) -> String? = { null }, save: (String) -> Unit) {
    val density = LocalDensity.current
    var error by remember { mutableStateOf<String?>(null) }
    val draft = remember { TextFieldState(initial) }
    val first = remember { FocusRequester() }
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalDensity provides density) {
            Column(Modifier.width(840.dp).background(Night, RoundedCornerShape(24.dp)).padding(48.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                Label(label.substringBefore(" ·"), 32, bold = true)
                Label(label.substringAfter(" · ", if (secret) "留空清除" else "HTTPS 地址，留空不连接"), 21, Muted)
                Field(if (numeric) "留空恢复默认值" else "未设置", draft, if (numeric) KeyboardType.Number else if (secret) KeyboardType.Password else KeyboardType.Text,
                    Modifier.focusRequester(first))
                error?.let { Label(it,21,Color(0xffffb476)) }
                Row {
                    Action("确定") {
                        val value = draft.text.toString()
                        error = validate(value)
                        if (error == null) {
                            save(value)
                            dismiss()
                        }
                    }
                    if (initial.isNotEmpty()) Action("清空") { draft.edit { replace(0,length,"") } }
                    Action("取消") { dismiss() }
                }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
        }
    }
}
