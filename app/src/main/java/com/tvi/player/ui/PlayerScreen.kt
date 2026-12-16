package com.tvi.player.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.tvi.player.data.CategoryEntity
import com.tvi.player.data.ChannelEntity
import com.tvi.player.data.LocalWebServer
import com.tvi.player.data.PlaylistRepository
import com.tvi.player.data.TviDatabase
import com.tvi.player.player.EnhancementConfig
import com.tvi.player.player.StreamHudInfo
import com.tvi.player.player.TviPlayerEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.util.VLCVideoLayout

enum class ActivePanel { NONE, CHANNELS, ENHANCEMENT, SETTINGS }

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PlayerScreen(
    repository: PlaylistRepository,
    syncTrigger: Int,
    onRequestSync: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val dao = remember { TviDatabase.getInstance(context).dao() }
    val playerEngine = remember { TviPlayerEngine(context).apply { init() } }

    var activePanel by remember { mutableStateOf(ActivePanel.NONE) }
    var showControls by remember { mutableStateOf(true) }
    var showHud by remember { mutableStateOf(true) }
    var enhancementConfig by remember { mutableStateOf(EnhancementConfig()) }
    var hudInfo by remember { mutableStateOf(StreamHudInfo()) }

    var categories by remember { mutableStateOf<List<CategoryEntity>>(emptyList()) }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var channels by remember { mutableStateOf<List<ChannelEntity>>(emptyList()) }
    var currentChannelName by remember { mutableStateOf("TVi — أضف اشتراكك من الإعدادات") }
    var sortMode by remember { mutableStateOf(repository.getSortMode()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    // للخروج الكامل عند الضغط مرتين على زر الرجوع
    var lastBackPressTime by remember { mutableStateOf(0L) }

    val rootFocus = remember { FocusRequester() }
    val controlsFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }

    val tvButtonColors = ButtonDefaults.colors(
        containerColor = Color(0xFF1F2937),
        contentColor = Color.White,
        focusedContainerColor = Color(0xFF4CC9F0),
        focusedContentColor = Color.Black
    )

    // إيقاف البث والصوت فوراً عند الخروج للخلفية (زر Home)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                playerEngine.release()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            playerEngine.release()
        }
    }

    // تحميل القنوات والمجموعات من قاعدة البيانات
    suspend fun loadData() {
        categories = dao.getVisibleCategories()
        channels = dao.getChannels(selectedCategoryId, sortMode)
    }

    LaunchedEffect(syncTrigger, selectedCategoryId, sortMode) {
        loadData()
        if (channels.isNotEmpty() && currentChannelName.startsWith("TVi")) {
            val first = channels.first()
            currentChannelName = first.name
            playerEngine.play(first.streamUrl, enhancementConfig)
        }
    }

    // التحكم بزر الرجوع: يغلق القائمة أولاً، ثم الضغط مرتين يخرج نهائياً ويوقف القناة
    BackHandler(enabled = true) {
        if (activePanel != ActivePanel.NONE) {
            activePanel = ActivePanel.NONE
        } else if (showControls) {
            showControls = false
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBackPressTime < 2000) {
                playerEngine.release()
                (context as? Activity)?.finishAffinity()
            } else {
                lastBackPressTime = now
                statusMessage = "اضغط مرة أخرى على زر الرجوع للخروج الكامل"
                scope.launch {
                    delay(2000)
                    statusMessage = null
                }
            }
        }
    }

    // نقل التركيز وإخفاء الشريط السفلي تلقائياً
    LaunchedEffect(showControls, activePanel) {
        if (activePanel != ActivePanel.NONE) {
            delay(100)
            runCatching { panelFocus.requestFocus() }
        } else if (showControls) {
            delay(100)
            runCatching { controlsFocus.requestFocus() }
            delay(5000)
            if (activePanel == ActivePanel.NONE) {
                showControls = false
                runCatching { rootFocus.requestFocus() }
            }
        } else {
            runCatching { rootFocus.requestFocus() }
        }
    }

    // تحديث شريط HUD كل ثانية
    LaunchedEffect(Unit) {
        while (true) {
            hudInfo = playerEngine.getLiveHudInfo()
            delay(1000)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocus)
            .focusable()
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type == KeyEventType.KeyDown && !showControls && activePanel == ActivePanel.NONE) {
                    showControls = true
                    true
                } else {
                    false
                }
            }
    ) {
        // 1. سطح عرض الفيديو
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                VLCVideoLayout(ctx).also { layout ->
                    playerEngine.attachView(layout)
                }
            }
        )

        // 2. شريط معلومات البث الحي (HUD)
        if (showHud) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(16.dp)
                    .background(Color(0xAA0D1117), RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(text = currentChannelName, color = Color.White, fontSize = 14.sp)
                Text(text = hudInfo.resolution, color = Color(0xFF4CC9F0), fontSize = 14.sp)
                Text(text = hudInfo.fps, color = Color(0xFF80ED99), fontSize = 14.sp)
                Text(text = "${hudInfo.bitrateKbps} kbps", color = Color(0xFFFFD166), fontSize = 14.sp)
            }
        }

        // رسالة تنبيه مؤقتة (مثل رسالة الخروج المزدوج)
        statusMessage?.let { msg ->
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 80.dp)
                    .background(Color(0xDD0D1117), RoundedCornerShape(10.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Text(text = msg, color = Color(0xFFFFD166), fontSize = 16.sp)
            }
        }

        // 3. الشريط السفلي السريع (يختفي تلقائياً بعد 5 ثوانٍ)
        if (showControls && activePanel == ActivePanel.NONE) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    modifier = Modifier.focusRequester(controlsFocus),
                    colors = tvButtonColors,
                    onClick = { activePanel = ActivePanel.CHANNELS }
                ) { Text("القنوات") }

                Button(
                    colors = tvButtonColors,
                    onClick = { activePanel = ActivePanel.ENHANCEMENT }
                ) { Text("رفع الجودة") }

                Button(
                    colors = tvButtonColors,
                    onClick = { showHud = !showHud }
                ) { Text(if (showHud) "إخفاء HUD" else "إظهار HUD") }

                Button(
                    colors = tvButtonColors,
                    onClick = { activePanel = ActivePanel.SETTINGS }
                ) { Text("الإعدادات / الاشتراك") }
            }
        }

        // 4. قائمة القنوات الجانبية بأسلوب رسيفرات beIN (على الجانب فوق البث مباشرة)
        if (activePanel == ActivePanel.CHANNELS) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(0.46f)
                    .background(Color(0xE00B0F14))
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // عمود المجموعات
                Column(modifier = Modifier.weight(0.42f).fillMaxHeight()) {
                    Text("المجموعات", color = Color(0xFF4CC9F0), fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            Button(
                                modifier = Modifier.fillMaxWidth().focusRequester(panelFocus),
                                colors = tvButtonColors,
                                onClick = { selectedCategoryId = null }
                            ) { Text("الكل") }
                        }
                        itemsIndexed(categories) { _, cat ->
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                colors = tvButtonColors,
                                onClick = { selectedCategoryId = cat.categoryId }
                            ) { Text(cat.name, maxLines = 1) }
                        }
                    }
                }

                // عمود القنوات المرقم بأسلوب beIN
                Column(modifier = Modifier.weight(0.58f).fillMaxHeight()) {
                    Text("القنوات (${channels.size})", color = Color(0xFF80ED99), fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(channels) { index, ch ->
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                colors = tvButtonColors,
                                onClick = {
                                    currentChannelName = "${index + 1}  ${ch.name}"
                                    playerEngine.play(ch.streamUrl, enhancementConfig)
                                    activePanel = ActivePanel.NONE
                                    showControls = false
                                }
                            ) {
                                Text("${index + 1} | ${ch.name}", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // 5. الشريط الجانبي لرفع الجودة (26% — تعديل فوري بدون إعادة تشغيل)
        if (activePanel == ActivePanel.ENHANCEMENT) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.26f)
                    .background(Color(0xD90D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("رفع الجودة (مباشر)", color = Color(0xFF4CC9F0), fontSize = 16.sp)

                Button(
                    modifier = Modifier.fillMaxWidth().focusRequester(panelFocus),
                    colors = tvButtonColors,
                    onClick = {
                        val updated = enhancementConfig.copy(masterEnabled = !enhancementConfig.masterEnabled)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) { Text(if (enhancementConfig.masterEnabled) "الحالة: محسن (أصلي؟)" else "الحالة: أصلي (تفعيل؟)") }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        val next = if (enhancementConfig.contrast >= 1.4f) 1.0f else enhancementConfig.contrast + 0.1f
                        val updated = enhancementConfig.copy(masterEnabled = true, contrast = next)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) { Text("التباين: ${String.format("%.1f", enhancementConfig.contrast)}x") }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        val next = if (enhancementConfig.saturation >= 1.5f) 1.0f else enhancementConfig.saturation + 0.1f
                        val updated = enhancementConfig.copy(masterEnabled = true, saturation = next)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) { Text("الألوان: ${String.format("%.1f", enhancementConfig.saturation)}x") }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        val next = if (enhancementConfig.brightness >= 30f) -10f else enhancementConfig.brightness + 10f
                        val updated = enhancementConfig.copy(masterEnabled = true, brightness = next)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) { Text("السطوع: ${enhancementConfig.brightness.toInt()}") }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        val reset = EnhancementConfig()
                        enhancementConfig = reset
                        playerEngine.applyLiveVisualEnhancement(reset)
                    }
                ) { Text("استعادة الافتراضي") }
            }
        }

        // 6. الشريط الجانبي للإعدادات وإضافة الاشتراك عبر الجوال
        if (activePanel == ActivePanel.SETTINGS) {
            val ip = remember { LocalWebServer.getLocalIpAddress() }
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.32f)
                    .background(Color(0xE60D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("الإعدادات والاشتراك", color = Color(0xFF4CC9F0), fontSize = 16.sp)
                Text(
                    text = "لإضافة اشتراك Xtream أو M3U أو الصوتيات، افتح هذا الرابط من جوالك على نفس الواي فاي:",
                    color = Color.LightGray,
                    fontSize = 13.sp
                )
                Text(
                    text = "http://$ip:8080",
                    color = Color(0xFF80ED99),
                    fontSize = 18.sp
                )

                // تغيير ترتيب القنوات (تلقائي / أبجدي / يدوي)
                Button(
                    modifier = Modifier.fillMaxWidth().focusRequester(panelFocus),
                    colors = tvButtonColors,
                    onClick = {
                        val next = when (sortMode) {
                            "AUTO" -> "ALPHA"
                            "ALPHA" -> "MANUAL"
                            else -> "AUTO"
                        }
                        sortMode = next
                        repository.setSortMode(next)
                    }
                ) {
                    val label = when (sortMode) {
                        "ALPHA" -> "أبجدي (A-Z)"
                        "MANUAL" -> "يدوي"
                        else -> "تلقائي (السيرفر)"
                    }
                    Text("ترتيب القنوات: $label")
                }

                // تحديث القنوات يدوياً
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        statusMessage = "جاري تحديث القنوات..."
                        onRequestSync()
                    }
                ) { Text("تحديث قائمة القنوات الآن") }

                // إخفاء المجموعة المحددة حالياً
                if (selectedCategoryId != null) {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        colors = tvButtonColors,
                        onClick = {
                            scope.launch {
                                dao.setCategoryHidden(selectedCategoryId!!, true)
                                selectedCategoryId = null
                                loadData()
                            }
                        }
                    ) { Text("إخفاء المجموعة الحالية") }
                }
            }
        }
    }
}
