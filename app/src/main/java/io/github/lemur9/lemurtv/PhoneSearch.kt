package io.github.lemur9.lemurtv

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun PhoneSearch(remote: WebRemote) {
    Column(Modifier.fillMaxWidth().padding(top = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp)) {
        Label("扫码输入片名", 32, bold = true)
        if (remote.link.isNotBlank()) {
            ScanCode(remote.link.replace("/#", "/#search."))
            Label("手机和电视需连接同一个可信局域网", 22, Muted)
        } else Label(remote.message.ifBlank { "请检查局域网连接" }, 22, Muted)
    }
}
