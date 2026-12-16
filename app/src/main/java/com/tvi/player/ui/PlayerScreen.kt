package com.tvi.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.tvi.player.player.EnhancementConfig
import com.tvi.player.player.StreamHudInfo
import com.tvi.player.player.TviPlayerEngine
import kotlinx.coroutines.delay
import org.videolan.libvlc.util.VLCVideoLayout

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PlayerScreen(testStreamUrl: String) {
    val context = LocalContext.current
    val playerEngine = remember {
        TviPlayerEngine(context).apply { init() }
    }

    var enhancementConfig by remember { mutableStateOf(EnhancementConfig()) }
    var showEnhancementPanel by remember { mutableStateOf(false) }
    var showHud by remember { mutableStateOf(true) }
    var showControls by remember { mutableStateOf(true) }
    var hudInfo by remember { mutableStateOf(StreamHudInfo()) }

    val rootFocusRequester = remember { FocusRequester() }
    val controlsFocusRequester = remember { FocusRequester() }
    val panelFocusRequester = remember { FocusRequester() }

    // ألوان واضحة جداً للريموت: سماوي ساطع عند التحديد، ورمادي داكن عند عدم التحديد
    val tvButtonColors = ButtonDefaults.colors(
        containerColor = Color(0xFF1F2937),
        contentColor = Color.White,
        focusedContainerColor = Color(0xFF4CC9F0),
        focusedContentColor = Color.Black
    )

    // زر الرجوع في الريموت يغلق القوائم بدلاً من إغلاق التطبيق
    BackHandler(enabled = showEnhancementPanel || showControls) {
        if (showEnhancementPanel) {
            showEnhancementPanel = false
        } else {
            showControls = false
        }
    }

    // نقل التركيز تلقائياً لأول زر عند فتح الشريط السفلي أو القائمة الجانبية
    LaunchedEffect(showControls, showEnhancementPanel) {
        if (showEnhancementPanel) {
            delay(100)
            runCatching { panelFocusRequester.requestFocus() }
        } else if (showControls) {
            delay(100)
            runCatching { controlsFocusRequester.requestFocus() }
            delay(5000)
            if (!showEnhancementPanel) {
                showControls = false
                runCatching { rootFocusRequester.requestFocus() }
            }
        } else {
            runCatching { rootFocusRequester.requestFocus() }
        }
    }

    // تحديث شريط معلومات البث الحي كل ثانية
    LaunchedEffect(Unit) {
        while (true) {
            hudInfo = playerEngine.getLiveHudInfo()
            delay(1000)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            playerEngine.release()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocusRequester)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type == KeyEventType.KeyDown && !showControls && !showEnhancementPanel) {
                    showControls = true
                    true
                } else {
                    false
                }
            }
    ) {
        // 1. سطح عرض الفيديو (LibVLC)
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                VLCVideoLayout(ctx).also { layout ->
                    playerEngine.attachView(layout)
                    playerEngine.play(testStreamUrl, enhancementConfig)
                }
            }
        )

        // 2. شريط معلومات البث الحي (Stream HUD)
        if (showHud) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(16.dp)
                    .background(Color(0xAA0D1117), RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(text = hudInfo.resolution, color = Color(0xFF4CC9F0), fontSize = 14.sp)
                Text(text = hudInfo.fps, color = Color(0xFF80ED99), fontSize = 14.sp)
                Text(text = hudInfo.codec, color = Color.White, fontSize = 14.sp)
                Text(text = "${hudInfo.bitrateKbps} kbps", color = Color(0xFFFFD166), fontSize = 14.sp)
            }
        }

        // 3. أزرار التحكم السريعة (تختفي بعد 5 ثوانٍ)
        if (showControls && !showEnhancementPanel) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    modifier = Modifier.focusRequester(controlsFocusRequester),
                    colors = tvButtonColors,
                    onClick = { showEnhancementPanel = true }
                ) {
                    Text("رفع الجودة")
                }
                Button(
                    colors = tvButtonColors,
                    onClick = { showHud = !showHud }
                ) {
                    Text(if (showHud) "إخفاء HUD" else "إظهار HUD")
                }
            }
        }

        // 4. الشريط الجانبي لرفع الجودة (24% من العرض — تعديل فوري بدون إعادة تشغيل الفيديو)
        if (showEnhancementPanel) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.26f)
                    .background(Color(0xD90D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(text = "رفع الجودة (مباشر)", color = Color(0xFF4CC9F0), fontSize = 16.sp)

                // المقارنة الفورية (أصلي / محسن) بدون إعادة تشغيل
                Button(
                    modifier = Modifier.fillMaxWidth().focusRequester(panelFocusRequester),
                    colors = tvButtonColors,
                    onClick = {
                        val updated = enhancementConfig.copy(masterEnabled = !enhancementConfig.masterEnabled)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) {
                    Text(if (enhancementConfig.masterEnabled) "الحالة: محسن (أصلي؟)" else "الحالة: أصلي (تفعيل؟)")
                }

                // التباين (فوري)
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        val next = if (enhancementConfig.contrast >= 1.4f) 1.0f else enhancementConfig.contrast + 0.1f
                        val updated = enhancementConfig.copy(masterEnabled = true, contrast = next)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) {
                    Text("التباين: ${String.format("%.1f", enhancementConfig.contrast)}x")
                }

                // تشبع الألوان (فوري)
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        val next = if (enhancementConfig.saturation >= 1.5f) 1.0f else enhancementConfig.saturation + 0.1f
                        val updated = enhancementConfig.copy(masterEnabled = true, saturation = next)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) {
                    Text("الألوان: ${String.format("%.1f", enhancementConfig.saturation)}x")
                }

                // السطوع (فوري)
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        val next = if (enhancementConfig.brightness >= 30f) -10f else enhancementConfig.brightness + 10f
                        val updated = enhancementConfig.copy(masterEnabled = true, brightness = next)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) {
                    Text("السطوع: ${enhancementConfig.brightness.toInt()}")
                }

                // استعادة الافتراضي (فوري)
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        val reset = EnhancementConfig()
                        enhancementConfig = reset
                        playerEngine.applyLiveVisualEnhancement(reset)
                    }
                ) {
                    Text("استعادة الافتراضي")
                }

                Spacer(modifier = Modifier.weight(1f))

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        showEnhancementPanel = false
                        showControls = false
                    }
                ) {
                    Text("إغلاق القائمة")
                }
            }
        }
    }
}
