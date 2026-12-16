package com.tvi.player

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import com.tvi.player.data.LocalWebServer
import com.tvi.player.data.PlaylistRepository
import com.tvi.player.ui.PlayerScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var webServer: LocalWebServer? = null
    private lateinit var repository: PlaylistRepository
    private val syncTriggerState = mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // منع دخول الشاومي بوكس في وضع السكرين سيفر أثناء تشغيل التطبيق
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        repository = PlaylistRepository(this)

        webServer = LocalWebServer(repository) {
            triggerPlaylistSync()
        }.also {
            runCatching { it.start() }
        }

        setContent {
            val trigger by syncTriggerState
            PlayerScreen(
                repository = repository,
                syncTrigger = trigger,
                onRequestSync = { triggerPlaylistSync() }
            )
        }
    }

    private fun triggerPlaylistSync() {
        CoroutineScope(Dispatchers.IO).launch {
            repository.syncCurrentSubscription()
            syncTriggerState.value += 1
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        webServer?.stop()
    }
}
