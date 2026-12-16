package com.tvi.player.ui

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
    // تهيئة المحرك فورياً قبل إنشاء شاشة العرض لمنع الشاشة السوداء
    val playerEngine = remember {
        TviPlayerEngine(context).apply { init() }
    }

    var enhancementConfig by remember { mutableStateOf(EnhancementConfig()) }
    var showEnhancementPanel by remember { mutableStateOf(false) }
    var showHud by remember { mutableStateOf(true) }
    var showControls by remember { mutableStateOf(true) }
    var hudInfo by remember { mutableStateOf(StreamHudInfo()) }
    val rootFocusRequester = remember { FocusRequester() }

    // إخفاء الأزرار تلقائياً بعد 4 ثوانٍ لتبقى الشاشة نظيفة
    LaunchedEffect(showControls, showEnhancementPanel) {
        if (showControls && !showEnhancementPanel) {
            delay(4000)
            showControls = false
            rootFocusRequester.requestFocus()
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
        // 1. سطح عرض الفيديو (LibVLC) مع ربط الشاشة أولاً ثم التشغيل
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                VLCVideoLayout(ctx).also { layout ->
                    playerEngine.attachView(layout)
                    playerEngine.play(testStreamUrl, enhancementConfig)
                }
            }
        )

        // 2. شريط معلومات البث الحي (Stream HUD) في الأعلى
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

        // 3. أزرار التحكم (تظهر عند الضغط بالريموت وتختفي تلقائياً بعد 4 ثوانٍ)
        if (showControls && !showEnhancementPanel) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(onClick = { showEnhancementPanel = true }) {
                    Text("رفع الجودة")
                }
                Button(onClick = { showHud = !showHud }) {
                    Text(if (showHud) "إخفاء HUD" else "إظهار HUD")
                }
            }
        }

        // 4. الشريط الجانبي لرفع الجودة (24% من عرض الشاشة فوق الصورة مباشرة)
        if (showEnhancementPanel) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.24f)
                    .background(Color(0xCC0D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(text = "رفع الجودة (مباشر)", color = Color(0xFF4CC9F0), fontSize = 16.sp)

                Button(onClick = {
                    val updated = enhancementConfig.copy(masterEnabled = !enhancementConfig.masterEnabled)
                    enhancementConfig = updated
                    playerEngine.reloadWithEnhancement(updated)
                }) {
                    Text(if (enhancementConfig.masterEnabled) "الحالة: محسن (اضغط للأصلي)" else "الحالة: أصلي (مطفأ)")
                }

                Button(onClick = {
                    val updated = enhancementConfig.copy(
                        masterEnabled = true,
                        deinterlaceYadif2x = !enhancementConfig.deinterlaceYadif2x
                    )
                    enhancementConfig = updated
                    playerEngine.reloadWithEnhancement(updated)
                }) {
                    Text("تنعيم 1080i: ${if (enhancementConfig.deinterlaceYadif2x) "مفعل" else "مطفأ"}")
                }

                Button(onClick = {
                    val next = if (enhancementConfig.sharpenLevel >= 1.0f) 0f else enhancementConfig.sharpenLevel + 0.25f
                    val updated = enhancementConfig.copy(masterEnabled = true, sharpenLevel = next)
                    enhancementConfig = updated
                    playerEngine.reloadWithEnhancement(updated)
                }) {
                    Text("الحدة: ${(enhancementConfig.sharpenLevel * 100).toInt()}%")
                }

                Button(onClick = {
                    val nextContrast = if (enhancementConfig.contrast >= 1.3f) 1.0f else enhancementConfig.contrast + 0.1f
                    val updated = enhancementConfig.copy(
                        masterEnabled = true,
                        contrast = nextContrast,
                        saturation = nextContrast
                    )
                    enhancementConfig = updated
                    playerEngine.reloadWithEnhancement(updated)
                }) {
                    Text("التباين والألوان: ${String.format("%.1f", enhancementConfig.contrast)}x")
                }

                Button(onClick = {
                    val reset = EnhancementConfig()
                    enhancementConfig = reset
                    playerEngine.reloadWithEnhancement(reset)
                }) {
                    Text("استعادة الافتراضي")
                }

                Spacer(modifier = Modifier.weight(1f))

                Button(onClick = {
                    showEnhancementPanel = false
                    showControls = false
                }) {
                    Text("إغلاق القائمة")
                }
            }
        }
    }
}
