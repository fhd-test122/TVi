package com.tvi.player.ui

import android.app.Activity
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.tvi.player.data.CategoryEntity
import com.tvi.player.data.ChannelEntity
import com.tvi.player.data.LocalWebServer
import com.tvi.player.data.PlaylistRepository
import com.tvi.player.data.TviDatabase
import com.tvi.player.player.AudioTrackOption
import com.tvi.player.player.EnhancementConfig
import com.tvi.player.player.StreamHudInfo
import com.tvi.player.player.TviPlayerEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.util.VLCVideoLayout

enum class ActivePanel {
    NONE, CHANNELS, ENHANCEMENT, AUDIO_TRACKS, MANAGE_CATEGORIES, SETTINGS, DIRECT_INPUT
}

private fun generateQrBitmap(content: String, size: Int = 260): ImageBitmap? {
    return runCatching {
        val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
        for (x in 0 until size) {
            for (y in 0 until size) {
                bmp.setPixel(x, y, if (bitMatrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }
        }
        bmp.asImageBitmap()
    }.getOrNull()
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun LiveHudOverlay(
    channelName: String,
    playerEngine: TviPlayerEngine,
    modifier: Modifier = Modifier
) {
    var hudInfo by remember { mutableStateOf(StreamHudInfo()) }
    LaunchedEffect(Unit) {
        while (true) {
            hudInfo = playerEngine.getLiveHudInfo()
            delay(1200)
        }
    }

    Row(
        modifier = modifier
            .padding(16.dp)
            .background(Color(0xB30D1117), RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = channelName, color = Color.White, fontSize = 14.sp)
        // تقييم البث بجانب اسم القناة مباشرة (مثال: ★ 5/4)
        if (hudInfo.ratingText != "--") {
            Text(text = "★ ${hudInfo.ratingText}", color = Color(0xFFFFD166), fontSize = 14.sp)
        }
        Text(text = hudInfo.qualityLabel, color = Color(0xFF4CC9F0), fontSize = 14.sp)
        Text(text = hudInfo.fps, color = Color(0xFF80ED99), fontSize = 14.sp)
        Text(
            text = if (hudInfo.bitrateKbps > 0) "${hudInfo.bitrateKbps} kbps" else "-- kbps",
            color = Color.LightGray,
            fontSize = 14.sp
        )
    }
}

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
    var showControls by remember { mutableStateOf(false) }
    var showHud by remember { mutableStateOf(true) }
    var enhancementConfig by remember { mutableStateOf(EnhancementConfig()) }

    var visibleCategories by remember { mutableStateOf<List<CategoryEntity>>(emptyList()) }
    var allCategories by remember { mutableStateOf<List<CategoryEntity>>(emptyList()) }
    var selectedCategoryId by remember { mutableStateOf(repository.getLastCategoryId()) }
    var channels by remember { mutableStateOf<List<ChannelEntity>>(emptyList()) }
    var currentChannelId by remember { mutableStateOf<Int?>(null) }
    var currentChannelName by remember { mutableStateOf("TVi — أضف اشتراكك من الإعدادات") }
    var sortMode by remember { mutableStateOf(repository.getSortMode()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var audioTracks by remember { mutableStateOf<List<AudioTrackOption>>(emptyList()) }
    var currentAudioTrackId by remember { mutableStateOf(-1) }
    var hasAutoPlayed by remember { mutableStateOf(false) }
    var lastBackPressTime by remember { mutableStateOf(0L) }

    // حقول الإدخال المباشر داخل التطبيق
    var inputHost by remember { mutableStateOf("") }
    var inputUser by remember { mutableStateOf("") }
    var inputPass by remember { mutableStateOf("") }
    var inputM3u by remember { mutableStateOf("") }

    val rootFocus = remember { FocusRequester() }
    val controlsFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    val playingChannelFocus = remember { FocusRequester() }
    val firstChannelFocus = remember { FocusRequester() }
    val lastChannelFocus = remember { FocusRequester() }
    val firstCategoryFocus = remember { FocusRequester() }
    val lastCategoryFocus = remember { FocusRequester() }

    val channelsListState = rememberLazyListState()
    val categoriesListState = rememberLazyListState()

    val tvButtonColors = ButtonDefaults.colors(
        containerColor = Color(0xFF1F2937),
        contentColor = Color.White,
        focusedContainerColor = Color(0xFF4CC9F0),
        focusedContentColor = Color.Black
    )

    val playingChannelColors = ButtonDefaults.colors(
        containerColor = Color(0xFF1B4332),
        contentColor = Color(0xFF80ED99),
        focusedContainerColor = Color(0xFF80ED99),
        focusedContentColor = Color.Black
    )

    fun showTempMessage(msg: String, durationMs: Long = 2000) {
        statusMessage = msg
        scope.launch {
            delay(durationMs)
            if (statusMessage == msg) statusMessage = null
        }
    }

    fun playChannel(ch: ChannelEntity, index: Int) {
        currentChannelId = ch.streamId
        currentChannelName = "${index + 1}  ${ch.name}"
        repository.saveLastChannel(ch.streamId, selectedCategoryId)
        playerEngine.play(ch.streamUrl, enhancementConfig)
    }

    // إيقاف البث عند الخروج للشاشة الرئيسية، واستئنافه تلقائياً عند العودة بدون الحاجة لفرض إيقاف
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> playerEngine.stopPlayback()
                Lifecycle.Event.ON_START -> playerEngine.resumePlayback()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            playerEngine.release()
        }
    }

    suspend fun loadData() {
        visibleCategories = dao.getVisibleCategories()
        allCategories = dao.getAllCategories()
        channels = dao.getChannels(selectedCategoryId, sortMode)
    }

    LaunchedEffect(syncTrigger) {
        loadData()
        if (syncTrigger > 0) {
            showTempMessage("تم تحديث القنوات بنجاح (${channels.size} قناة)")
        }
        if (!hasAutoPlayed && channels.isNotEmpty()) {
            hasAutoPlayed = true
            val lastId = repository.getLastChannelId()
            val idx = channels.indexOfFirst { it.streamId == lastId }.takeIf { it >= 0 } ?: 0
            playChannel(channels[idx], idx)
        }
    }

    LaunchedEffect(selectedCategoryId, sortMode) {
        loadData()
    }

    // التمرير التلقائي والتركيز على القناة التي تعمل عند فتح قائمة القنوات
    LaunchedEffect(activePanel) {
        if (activePanel == ActivePanel.CHANNELS && channels.isNotEmpty()) {
            val playingIdx = channels.indexOfFirst { it.streamId == currentChannelId }.takeIf { it >= 0 } ?: 0
            channelsListState.scrollToItem(playingIdx)
            delay(120)
            runCatching { playingChannelFocus.requestFocus() }
        }
    }

    BackHandler(enabled = true) {
        if (activePanel == ActivePanel.DIRECT_INPUT || activePanel == ActivePanel.MANAGE_CATEGORIES) {
            activePanel = ActivePanel.SETTINGS
        } else if (activePanel != ActivePanel.NONE) {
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
                showTempMessage("اضغط مرة أخرى على زر الرجوع للخروج الكامل")
            }
        }
    }

    LaunchedEffect(showControls, activePanel) {
        if (activePanel != ActivePanel.NONE && activePanel != ActivePanel.CHANNELS) {
            delay(100)
            runCatching { panelFocus.requestFocus() }
        } else if (showControls && activePanel == ActivePanel.NONE) {
            delay(100)
            runCatching { controlsFocus.requestFocus() }
            delay(5000)
            if (activePanel == ActivePanel.NONE) {
                showControls = false
                runCatching { rootFocus.requestFocus() }
            }
        } else if (activePanel == ActivePanel.NONE) {
            runCatching { rootFocus.requestFocus() }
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
                    when (keyEvent.key) {
                        Key.DirectionUp, Key.ChannelUp -> {
                            if (channels.isNotEmpty()) {
                                val curIdx = channels.indexOfFirst { it.streamId == currentChannelId }
                                val nextIdx = if (curIdx <= 0) channels.lastIndex else curIdx - 1
                                playChannel(channels[nextIdx], nextIdx)
                                showTempMessage("${nextIdx + 1} | ${channels[nextIdx].name}", 1500)
                            }
                            true
                        }
                        Key.DirectionDown, Key.ChannelDown -> {
                            if (channels.isNotEmpty()) {
                                val curIdx = channels.indexOfFirst { it.streamId == currentChannelId }
                                val nextIdx = if (curIdx < 0 || curIdx >= channels.lastIndex) 0 else curIdx + 1
                                playChannel(channels[nextIdx], nextIdx)
                                showTempMessage("${nextIdx + 1} | ${channels[nextIdx].name}", 1500)
                            }
                            true
                        }
                        else -> {
                            showControls = true
                            true
                        }
                    }
                } else {
                    false
                }
            }
    ) {
        // 1. سطح عرض الفيديو (SurfaceView عتادي لسلاسة 50/60fps)
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                VLCVideoLayout(ctx).also { layout ->
                    playerEngine.attachView(layout)
                }
            }
        )

        // 2. شريط معلومات البث الحي (HUD) مع التقييم من 5 وجودة SD/HD/FHD/4K
        if (showHud) {
            LiveHudOverlay(
                channelName = currentChannelName,
                playerEngine = playerEngine,
                modifier = Modifier.align(Alignment.TopStart)
            )
        }

        // رسائل التنبيه المؤقتة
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

        // 3. الشريط السفلي السريع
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
                    onClick = {
                        audioTracks = playerEngine.getAudioTracks()
                        currentAudioTrackId = playerEngine.getCurrentAudioTrackId()
                        activePanel = ActivePanel.AUDIO_TRACKS
                    }
                ) { Text("صوتيات القناة") }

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
                ) { Text("الإعدادات") }
            }
        }

        // 4. قائمة القنوات الجانبية بأسلوب beIN مع التنقل الدائري والتركيز المباشر
        if (activePanel == ActivePanel.CHANNELS) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(0.48f)
                    .background(Color(0xE60B0F14))
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // عمود المجموعات مع التنقل الدائري (الأولى <-> الأخيرة)
                Column(modifier = Modifier.weight(0.40f).fillMaxHeight()) {
                    Text("المجموعات", color = Color(0xFF4CC9F0), fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(
                        state = categoriesListState,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item {
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(firstCategoryFocus)
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp && visibleCategories.isNotEmpty()) {
                                            scope.launch {
                                                categoriesListState.scrollToItem(visibleCategories.size)
                                                delay(70)
                                                runCatching { lastCategoryFocus.requestFocus() }
                                            }
                                            true
                                        } else false
                                    },
                                colors = if (selectedCategoryId == null) playingChannelColors else tvButtonColors,
                                onClick = { selectedCategoryId = null }
                            ) { Text("الكل") }
                        }
                        itemsIndexed(visibleCategories, key = { _, c -> c.categoryId }) { idx, cat ->
                            val isLastCat = idx == visibleCategories.lastIndex
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (isLastCat) Modifier.focusRequester(lastCategoryFocus) else Modifier)
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && isLastCat && ev.key == Key.DirectionDown) {
                                            scope.launch {
                                                categoriesListState.scrollToItem(0)
                                                delay(70)
                                                runCatching { firstCategoryFocus.requestFocus() }
                                            }
                                            true
                                        } else false
                                    },
                                colors = if (selectedCategoryId == cat.categoryId) playingChannelColors else tvButtonColors,
                                onClick = { selectedCategoryId = cat.categoryId }
                            ) { Text(cat.name, maxLines = 1) }
                        }
                    }
                }

                // عمود القنوات المرقم مع التنقل الدائري والتركيز المباشر على أول/آخر قناة
                Column(modifier = Modifier.weight(0.60f).fillMaxHeight()) {
                    Text("القنوات (${channels.size})", color = Color(0xFF80ED99), fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(
                        state = channelsListState,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        itemsIndexed(channels, key = { _, ch -> ch.streamId }) { index, ch ->
                            val isPlaying = ch.streamId == currentChannelId
                            val isFirst = index == 0
                            val isLast = index == channels.lastIndex

                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (isFirst) Modifier.focusRequester(firstChannelFocus) else Modifier)
                                    .then(if (isLast) Modifier.focusRequester(lastChannelFocus) else Modifier)
                                    .then(if (isPlaying || (currentChannelId == null && isFirst)) Modifier.focusRequester(playingChannelFocus) else Modifier)
                                    .onPreviewKeyEvent { keyEvent ->
                                        if (keyEvent.type == KeyEventType.KeyDown) {
                                            if (isFirst && keyEvent.key == Key.DirectionUp && channels.size > 1) {
                                                scope.launch {
                                                    channelsListState.scrollToItem(channels.lastIndex)
                                                    delay(70)
                                                    runCatching { lastChannelFocus.requestFocus() }
                                                }
                                                return@onPreviewKeyEvent true
                                            }
                                            if (isLast && keyEvent.key == Key.DirectionDown && channels.size > 1) {
                                                scope.launch {
                                                    channelsListState.scrollToItem(0)
                                                    delay(70)
                                                    runCatching { firstChannelFocus.requestFocus() }
                                                }
                                                return@onPreviewKeyEvent true
                                            }
                                        }
                                        false
                                    },
                                colors = if (isPlaying) playingChannelColors else tvButtonColors,
                                onClick = {
                                    playChannel(ch, index)
                                    activePanel = ActivePanel.NONE
                                    showControls = false
                                }
                            ) {
                                val prefix = if (isPlaying) "▶ " else ""
                                Text("$prefix${index + 1} | ${ch.name}", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // 5. شريط مسارات الصوت المدمجة في القناة
        if (activePanel == ActivePanel.AUDIO_TRACKS) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.28f)
                    .background(Color(0xE60D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("مسارات صوت القناة", color = Color(0xFF4CC9F0), fontSize = 16.sp)
                if (audioTracks.isEmpty()) {
                    Text("لا توجد مسارات صوتية متاحة حالياً", color = Color.LightGray, fontSize = 14.sp)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(audioTracks) { idx, track ->
                            val isSelected = track.id == currentAudioTrackId
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (idx == 0) Modifier.focusRequester(panelFocus) else Modifier),
                                colors = if (isSelected) playingChannelColors else tvButtonColors,
                                onClick = {
                                    playerEngine.selectAudioTrack(track.id)
                                    currentAudioTrackId = track.id
                                    showTempMessage("تم اختيار الصوت: ${track.name}", 1500)
                                }
                            ) {
                                Text(if (isSelected) "✓ ${track.name}" else track.name, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // 6. الشريط الجانبي لرفع الجودة (مدمج مع محرك VLC بدون التأثير على سلاسة 50/60fps)
        if (activePanel == ActivePanel.ENHANCEMENT) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.28f)
                    .background(Color(0xD90D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("رفع الجودة (يمين/يسار للتعديل)", color = Color(0xFF4CC9F0), fontSize = 15.sp)

                Button(
                    modifier = Modifier.fillMaxWidth().focusRequester(panelFocus),
                    colors = tvButtonColors,
                    onClick = {
                        enhancementConfig = enhancementConfig.copy(masterEnabled = !enhancementConfig.masterEnabled)
                        playerEngine.applyEnhancements(enhancementConfig)
                    }
                ) { Text(if (enhancementConfig.masterEnabled) "الحالة: محسن (اضغط للأصلي)" else "الحالة: أصلي (مطفأ)") }

                @Composable
                fun stepButton(label: String, value: Int, onUpdate: (Int) -> Unit) {
                    val sign = if (value > 0) "+$value" else "$value"
                    Button(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown) {
                                    when (ev.key) {
                                        Key.DirectionRight -> { if (value < 5) onUpdate(value + 1); true }
                                        Key.DirectionLeft -> { if (value > -5) onUpdate(value - 1); true }
                                        else -> false
                                    }
                                } else false
                            },
                        colors = tvButtonColors,
                        onClick = { onUpdate(if (value >= 5) -5 else value + 1) }
                    ) { Text("$label:  ◀  $sign  ▶") }
                }

                stepButton("التباين", enhancementConfig.contrastStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, contrastStep = v)
                }
                stepButton("الألوان", enhancementConfig.saturationStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, saturationStep = v)
                }
                stepButton("السطوع", enhancementConfig.brightnessStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, brightnessStep = v)
                }
                stepButton("الظلال (Gamma)", enhancementConfig.gammaStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, gammaStep = v)
                }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        enhancementConfig = enhancementConfig.copy(
                            masterEnabled = true,
                            deinterlaceYadif2x = !enhancementConfig.deinterlaceYadif2x
                        )
                    }
                ) { Text("تنعيم 1080i: ${if (enhancementConfig.deinterlaceYadif2x) "مفعل" else "مطفأ"}") }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = playingChannelColors,
                    onClick = { playerEngine.applyEnhancements(enhancementConfig) }
                ) { Text("تطبيق التعديلات على البث") }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        enhancementConfig = EnhancementConfig()
                        playerEngine.applyEnhancements(enhancementConfig)
                    }
                ) { Text("استعادة الافتراضي") }
            }
        }

        // 7. قائمة إدارة المجموعات (✓ ظاهرة / X مخفية)
        if (activePanel == ActivePanel.MANAGE_CATEGORIES) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.34f)
                    .background(Color(0xEB0D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("إدارة المجموعات (✓ ظاهرة / X مخفية)", color = Color(0xFF4CC9F0), fontSize = 15.sp)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(allCategories, key = { _, c -> c.categoryId }) { idx, cat ->
                        val mark = if (cat.isHidden) "[ X ]" else "[ ✓ ]"
                        Button(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (idx == 0) Modifier.focusRequester(panelFocus) else Modifier),
                            colors = if (cat.isHidden) tvButtonColors else playingChannelColors,
                            onClick = {
                                scope.launch {
                                    dao.setCategoryHidden(cat.categoryId, !cat.isHidden)
                                    loadData()
                                }
                            }
                        ) { Text("$mark  ${cat.name}", maxLines = 1) }
                    }
                }
            }
        }

        // 8. شاشة الإدخال المباشر للاشتراك داخل التطبيق
        if (activePanel == ActivePanel.DIRECT_INPUT) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.38f)
                    .background(Color(0xF20D1117))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("إدخال الاشتراك من الشاشة مباشرة", color = Color(0xFF4CC9F0), fontSize = 16.sp)

                @Composable
                fun tvInput(label: String, value: String, onValueChange: (String) -> Unit, mod: Modifier = Modifier) {
                    Column {
                        Text(label, color = Color.LightGray, fontSize = 12.sp)
                        BasicTextField(
                            value = value,
                            onValueChange = onValueChange,
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                            cursorBrush = SolidColor(Color(0xFF4CC9F0)),
                            modifier = mod
                                .fillMaxWidth()
                                .background(Color(0xFF1F2937), RoundedCornerShape(6.dp))
                                .border(1.dp, Color(0xFF4CC9F0), RoundedCornerShape(6.dp))
                                .padding(10.dp)
                        )
                    }
                }

                tvInput("رابط السيرفر (Xtream Host)", inputHost, { inputHost = it }, Modifier.focusRequester(panelFocus))
                tvInput("اسم المستخدم (Username)", inputUser, { inputUser = it })
                tvInput("كلمة المرور (Password)", inputPass, { inputPass = it })

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = playingChannelColors,
                    onClick = {
                        if (inputHost.isNotBlank() && inputUser.isNotBlank()) {
                            repository.saveXtreamCredentials(inputHost, inputUser, inputPass)
                            statusMessage = "جاري جلب قنوات Xtream..."
                            activePanel = ActivePanel.NONE
                            onRequestSync()
                        }
                    }
                ) { Text("حفظ وجلب اشتراك Xtream") }

                Spacer(Modifier.height(6.dp))
                tvInput("أو رابط M3U مباشر", inputM3u, { inputM3u = it })

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        if (inputM3u.isNotBlank()) {
                            repository.saveM3uUrl(inputM3u)
                            statusMessage = "جاري جلب رابط M3U..."
                            activePanel = ActivePanel.NONE
                            onRequestSync()
                        }
                    }
                ) { Text("حفظ وجلب رابط M3U") }
            }
        }

        // 9. شريط الإعدادات والاشتراك مع رمز QR Code
        if (activePanel == ActivePanel.SETTINGS) {
            val ip = remember { LocalWebServer.getLocalIpAddress() }
            val setupUrl = "http://$ip:8080"
            val qrBitmap = remember(setupUrl) { generateQrBitmap(setupUrl) }

            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.34f)
                    .background(Color(0xEB0D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("الإعدادات والاشتراك", color = Color(0xFF4CC9F0), fontSize = 16.sp)

                if (qrBitmap != null) {
                    Image(
                        bitmap = qrBitmap,
                        contentDescription = "QR Code",
                        modifier = Modifier
                            .size(130.dp)
                            .background(Color.White, RoundedCornerShape(8.dp))
                            .padding(6.dp)
                    )
                }
                Text(text = setupUrl, color = Color(0xFF80ED99), fontSize = 15.sp)

                Button(
                    modifier = Modifier.fillMaxWidth().focusRequester(panelFocus),
                    colors = tvButtonColors,
                    onClick = { activePanel = ActivePanel.DIRECT_INPUT }
                ) { Text("إدخال الاشتراك من الشاشة مباشرة") }

                Button(
                    modifier = Modifier.fillMaxWidth(),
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

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = { activePanel = ActivePanel.MANAGE_CATEGORIES }
                ) { Text("إدارة المجموعات (✓ / X)") }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        statusMessage = "جاري تحديث القنوات..."
                        onRequestSync()
                    }
                ) { Text("تحديث قائمة القنوات الآن") }
            }
        }
    }
}
