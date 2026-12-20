package io.github.lemur9.lemurtv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.tv.material3.MaterialTheme

class MainActivity : ComponentActivity() {
    internal val remote by lazy { WebRemote(this) }

    override fun onStop() {
        remote.stop()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Services.init(applicationContext)
        val account by viewModels<Account>()
        setContent { MaterialTheme { LemurApp(account) } }
    }
}
