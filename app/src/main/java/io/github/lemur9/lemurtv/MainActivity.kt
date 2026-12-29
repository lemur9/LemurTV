package io.github.lemur9.lemurtv

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.tv.material3.MaterialTheme

class MainActivity : ComponentActivity() {
    internal val updates by viewModels<AppUpdates>()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            io.github.lemur9.lemurtv.player.commentCache.evictAll()
            io.github.lemur9.lemurtv.player.VodManifest.clear()
            Services.artwork.evictAll()
        }
    }

    override fun onStart() {
        super.onStart()
        updates.startup()
    }

    internal val remote by lazy { WebRemote(this) }

    override fun onStop() {
        remote.stop()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diagnostics.load(applicationContext)
        Services.init(applicationContext)
        val account by viewModels<Account>()
        setContent { MaterialTheme { LemurApp(account) } }
    }
}
