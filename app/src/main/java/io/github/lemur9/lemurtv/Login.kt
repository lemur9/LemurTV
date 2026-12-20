package io.github.lemur9.lemurtv

import android.graphics.Bitmap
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
internal fun Field(hint: String, state: TextFieldState, type: KeyboardType, target: Modifier = Modifier) {
    val ime = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(editing) {
        if (editing) {
            withFrameNanos { }
            ime?.show()
        }
    }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    val modifier = target.onPreviewKeyEvent { event ->
        val select = event.key == Key.DirectionCenter || event.key == Key.Enter
        if (select && event.type == KeyEventType.KeyUp) {
            if (editing) ime?.show() else editing = true
        }
        select
    }.width(700.dp).height(82.dp).onFocusChanged {
            focused = it.isFocused
            if (!focused) editing = false
        }
        .background(Color(0xff16222c), shape)
        .border(3.dp, if (focused) Mint else Color.Transparent, shape).padding(horizontal = 24.dp)
    val style = TextStyle(color = Color.White, fontSize = 26.sp)
    val keyboard = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false, showKeyboardOnFocus = editing)
    val decoration = TextFieldDecorator { input ->
        Box(contentAlignment = Alignment.CenterStart) {
            if (state.text.isEmpty()) Label(hint, 24, Muted)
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
internal fun Login(account: Account) {
    val user = rememberTextFieldState()
    val address = rememberTextFieldState(account.address)
    val password = remember { TextFieldState() }
    val initial = remember { FocusRequester() }
    val submit = remember { FocusRequester() }
    BackHandler(account.busy && account.qr.isNotEmpty()) { account.cancelScan() }
    Row(Modifier.fillMaxSize().padding(horizontal = 100.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(R.drawable.lemur), null, Modifier.width(192.dp))
            Label("LemurTV", 62, Mint, true)
            Spacer(Modifier.height(20.dp))
            Label("连接你的 MoonTVPlus 站点", 24, Muted)
        }
        Column(Modifier.width(760.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            when {
                account.qr.isNotEmpty() -> {
                    Label("用手机扫码并在站点确认登录", 32, bold = true)
                    ScanCode(account.qr)
                    Action("取消扫码", Modifier.focusRequester(initial)) { account.cancelScan() }
                }
                account.busy -> Label(if (account.connected) "正在加载首页…" else "正在连接…", 32, Mint)
                account.connected -> {
                    Label(account.error, 25)
                    Row {
                        Action("重新加载", Modifier.focusRequester(initial)) { account.retry() }
                        Action("退出登录") { account.signOut() }
                    }
                }
                else -> {
                    Label("登录", 48, bold = true)
                    Field("服务地址  https://", address, KeyboardType.Uri, Modifier.focusRequester(initial))
                    Field("用户名", user, KeyboardType.Text)
                    Field("密码", password, KeyboardType.Password, Modifier.focusProperties { down = submit })
                    if (account.error.isNotEmpty()) Label(account.error, 22, Color(0xffffb19e))
                    Row {
                        Action("登录", Modifier.focusRequester(submit)) {
                            account.address = address.text.toString()
                            account.connect(user.text.toString(), password.text.toString(), false)
                            password.clearText()
                        }
                        Action("扫码登录") {
                            password.clearText()
                            account.address = address.text.toString()
                            account.connect("", "", true)
                        }
                        Action("离线预览", compact = true) { account.preview() }
                    }
                    Label("扫码只需填写服务地址。登录后可在设置中退出。", 21, Muted)
                }
            }
        }
    }
    LaunchedEffect(account.busy, account.qr) {
        if (!account.busy || account.qr.isNotEmpty()) initial.requestFocus()
    }
}
