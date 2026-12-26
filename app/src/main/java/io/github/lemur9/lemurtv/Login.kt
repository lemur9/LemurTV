package io.github.lemur9.lemurtv

import android.graphics.Bitmap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.clip
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.input.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

@Composable
internal fun Field(hint: String, state: TextFieldState, type: KeyboardType, target: Modifier = Modifier, search: Boolean = false) {
    val ime = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { }
            ime?.show()
        }
    }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(if (search) 13.dp else 14.dp)
    val modifier = target.onPreviewKeyEvent { event ->
        val select = event.key == Key.DirectionCenter || event.key == Key.Enter
        if (select && event.type == KeyEventType.KeyUp) {
            if (editing) ime?.show() else editing = true
        }
        select
    }.width(700.dp).height(if (search) 50.dp else 82.dp).onFocusChanged {
            focused = it.isFocused
            if (!focused) editing = false
        }
        .background(if (search) { if (focused) Mint.copy(.13f) else Color(0xff16232d) } else Color(0xff16222c), shape)
        .border(if (search) 2.dp else 3.dp, if (focused) {
            if (search) Mint.copy(.5f) else Mint
        } else Color.Transparent, shape).padding(horizontal = if (search) 20.dp else 24.dp)
    val style = TextStyle(color = Color.White, fontSize = if (search) 22.sp else 26.sp)
    val keyboard = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false, showKeyboardOnFocus = editing)
    val decoration = TextFieldDecorator { input ->
        Box(contentAlignment = Alignment.CenterStart) {
            if (state.text.isEmpty()) Label(hint, if (search) 22 else 24, if (search && focused) Mint else Muted)
            input()
        }
    }
    if (type == KeyboardType.Password) {
        BasicSecureTextField(state, modifier, textStyle = style, keyboardOptions = keyboard,
            textObfuscationMode = TextObfuscationMode.Hidden, cursorBrush = SolidColor(Mint), decorator = decoration)
    } else {
        BasicTextField(state, modifier, textStyle = style, keyboardOptions = keyboard,
            lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(Mint), decorator = decoration)
    }
}

@Composable
internal fun ScanCode(url: String) {
    val code = remember(url) {
        val bits = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 390, 390)
        val pixels = IntArray(bits.width * bits.height) {
            if (bits[it % bits.width, it / bits.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        Bitmap.createBitmap(pixels, bits.width, bits.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(code, "扫码登录", Modifier.size(390.dp))
}

@Composable
private fun RowScope.LoginButton(label: String, modifier: Modifier = Modifier, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val color by androidx.compose.animation.animateColorAsState(
        if (focused) Mint else Color(0xff1d303b), androidx.compose.animation.core.tween(110), label = "loginFocus")
    Box(modifier.weight(1f).height(76.dp).onFocusChanged { focused = it.isFocused }
        .clip(RoundedCornerShape(14.dp)).background(color)
        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = click),
        contentAlignment = Alignment.Center) {
        Label(label, 26, if (focused) Night else Color.White, bold = true)
    }
}

@Composable
internal fun Login(account: Account) {
    val user = rememberTextFieldState()
    val address = rememberTextFieldState(account.address)
    val password = remember { TextFieldState() }
    val initial = remember { FocusRequester() }
    val remote = (androidx.activity.compose.LocalActivity.current as MainActivity).remote
    var pairing by remember { mutableStateOf(false) }
    fun cancel() {
        pairing = false
        remote.stop()
        account.cancelScan()
    }
    if (pairing) DisposableEffect(remote) {
        onDispose { remote.stop() }
    }
    val submit = remember { FocusRequester() }
    BackHandler(pairing || account.qr.isNotEmpty()) { cancel() }
    Row(Modifier.fillMaxSize().padding(horizontal = 100.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.lemur), null, Modifier.width(192.dp))
            Label("LemurTV", 62, Mint, true)
            Spacer(Modifier.height(20.dp))
            Label("连接媒体服务", 24, Muted)
        }
        Column(Modifier.width(760.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            when {
                pairing && !account.connected -> {
                    when {
                        account.qr.isNotEmpty() -> {
                            Label("请在手机上确认登录", 36, bold = true)
                            Label(account.address, 23, Mint)
                        }
                        account.busy -> Label("正在连接服务…", 30, Mint)
                        remote.link.isNotBlank() -> {
                            Label("手机扫码登录", 40, bold = true)
                            ScanCode(remote.link.replace("/#", "/#login."))
                            Label("手机与电视连接同一局域网，在手机上填写服务地址", 22, Muted)
                            if (account.error.isNotBlank()) FailureNotice(account.error)
                        }
                        else -> Label(remote.message.ifBlank { "请检查局域网连接后重试" }, 24, Muted)
                    }
                    Action("取消扫码", Modifier.focusRequester(initial)) { cancel() }
                }
                account.qr.isNotEmpty() -> {
                    Label("用手机扫码并在站点确认登录", 32, bold = true)
                    ScanCode(account.qr)
                    Action("取消扫码", Modifier.focusRequester(initial)) { account.cancelScan() }
                }
                account.busy -> Label(if (account.connected) "正在加载首页…" else "正在连接…", 32, Mint)
                account.connected -> {
                    FailureNotice(account.error)
                    Row {
                        Action("重新加载", Modifier.focusRequester(initial)) { account.retry() }
                        Action("退出登录") { account.signOut() }
                    }
                }
                else -> {
                    Label("登录", 48, bold = true)
                    Field("服务域名或 HTTPS 地址", address, KeyboardType.Uri, Modifier.focusRequester(initial))
                    Field("用户名", user, KeyboardType.Text)
                    Field("密码", password, KeyboardType.Password, Modifier.focusProperties { down = submit })
                    if (account.error.isNotEmpty()) FailureNotice(account.error)
                    Row(Modifier.width(700.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        LoginButton("登录", Modifier.focusRequester(submit)) {
                            account.address = address.text.toString()
                            account.connect(user.text.toString(), password.text.toString(), false)
                            password.clearText()
                        }
                        LoginButton("扫码登录") {
                            password.clearText()
                            account.address = address.text.toString()
                            if (account.address.isBlank()) {
                                pairing = true
                                lanAddress()?.let { remote.start(it, login = account::phoneLogin) }
                            } else account.connect("", "", true)
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(account.busy, account.qr, pairing) {
        if (!account.busy || account.qr.isNotEmpty() || (pairing && !account.connected)) initial.requestFocus()
    }
}
