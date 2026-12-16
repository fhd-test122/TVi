package com.tvi.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.tvi.player.ui.PlayerScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            // رابط بث تجريبي للتأكد من عمل المحرك والـ HUD في المرحلة 2
            PlayerScreen(
                testStreamUrl = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
            )
        }
    }
}
