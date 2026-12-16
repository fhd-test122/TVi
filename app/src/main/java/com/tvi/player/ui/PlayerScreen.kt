package com.tvi.player.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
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
import com.tvi.player.player.AudioTrackOption
import com.tvi.player.player.EnhancementConfig
import com.tvi.player.player.StreamHudInfo
import com.tvi.player.player.TviPlayerEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.libvlc.util.VLCVideoLayout

enum class ActivePanel { NONE, CHANNELS, ENHANCEMENT, AUDIO_TRACKS, MANAGE_CATEGORIES, SETTINGS }

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun LiveHudOverlay(
    channelName: String,
    playerEngine: TviPlayerEngine,
    modifier: Modifier = Modifier
) {
    // عزل تحديث الـ HUD في مكون مستقل لمنع ثقل البث وإعادة رسم القوائم كل ثانية
    var hudInfo by remember { mutableStateOf(StreamHudInfo()) }
    LaunchedEffect(Unit) {
        while (true) {
            hudInfo = playerEngine.getLiveHudInfo()
            delay(1000)
        }
    }

    Row(
        modifier = modifier
            .padding(16.dp)
            .background(Color(0xAA0D1117), RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(text = channelName, color = Color.White, fontSize = 14.sp)
        Text(text = hudInfo.resolution, color = Color(0xFF4CC9F0), fontSize = 14.sp)
        Text(text = hudInfo.fps, color = Color(0xFF80ED99), fontSize = 14.sp)
        Text(
            text = if (hudInfo.bitrateKbps > 0) "${hudInfo.bitrateKbps} kbps" else "-- kbps",
            color = Color(0xFFFFD166),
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

    val rootFocus = remember { FocusRequester() }
    val controlsFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    val playingChannelFocus = remember { FocusRequester() }
    val channelsListState = rememberLazyListState()

    val tvButtonColors = ButtonDefaults.colors(
        containerColor = Color(0xFF1F2937),
        contentColor = Color.White,
        focusedContainerColor = Color(0xFF4CC9F0),
        focusedContentColor = Color.Black
    )

    // لون مميز للقناة التي تعمل حالياً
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

    // إيقاف البث فوراً عند الخروج للخلفية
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

    suspend fun loadData() {
        visibleCategories = dao.getVisibleCategories()
        allCategories = dao.getAllCategories()
        channels = dao.getChannels(selectedCategoryId, sortMode)
    }

    // إنهاء رسالة التحديث تلقائياً عند اكتمال المزامنة
    LaunchedEffect(syncTrigger) {
        loadData()
        if (syncTrigger > 0) {
            showTempMessage("تم تحديث القنوات بنجاح (${channels.size} قناة)")
        }
        // تشغيل آخر قناة مفتوحة تلقائياً عند فتح التطبيق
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
    LaunchedEffect(activePanel, channels) {
        if (activePanel == ActivePanel.CHANNELS && channels.isNotEmpty()) {
            val playingIdx = channels.indexOfFirst { it.streamId == currentChannelId }.takeIf { it >= 0 } ?: 0
            channelsListState.scrollToItem(playingIdx)
            delay(100)
            runCatching { playingChannelFocus.requestFocus() }
        }
    }

    // التحكم بزر الرجوع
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
                showTempMessage("اضغط مرة أخرى على زر الرجوع للخروج الكامل")
            }
        }
    }

    // نقل التركيز وإخفاء الشريط السفلي تلقائياً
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
                        // تقليب القنوات بالأعلى والأسفل مباشرة مثل الرسيفر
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
        // 1. سطح عرض الفيديو
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                VLCVideoLayout(ctx).also { layout ->
                    playerEngine.attachView(layout)
                }
            }
        )

        // 2. شريط معلومات البث الحي (معزول لمنع الثقل)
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

        // 4. قائمة القنوات الجانبية بأسلوب beIN مع التنقل الدائري (الأولى <-> الأخيرة)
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
                // عمود المجموعات
                Column(modifier = Modifier.weight(0.40f).fillMaxHeight()) {
                    Text("المجموعات", color = Color(0xFF4CC9F0), fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                colors = if (selectedCategoryId == null) playingChannelColors else tvButtonColors,
                                onClick = { selectedCategoryId = null }
                            ) { Text("الكل") }
                        }
                        itemsIndexed(visibleCategories, key = { _, c -> c.categoryId }) { _, cat ->
                            Button(
                                modifier = Modifier.fillMaxWidth(),
                                colors = if (selectedCategoryId == cat.categoryId) playingChannelColors else tvButtonColors,
                                onClick = { selectedCategoryId = cat.categoryId }
                            ) { Text(cat.name, maxLines = 1) }
                        }
                    }
                }

                // عمود القنوات المرقم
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
                                    .then(if (isPlaying || (currentChannelId == null && isFirst)) Modifier.focusRequester(playingChannelFocus) else Modifier)
                                    .onPreviewKeyEvent { keyEvent ->
                                        if (keyEvent.type == KeyEventType.KeyDown) {
                                            if (isFirst && keyEvent.key == Key.DirectionUp && channels.size > 1) {
                                                scope.launch { channelsListState.scrollToItem(channels.lastIndex) }
                                                return@onPreviewKeyEvent true
                                            }
                                            if (isLast && keyEvent.key == Key.DirectionDown && channels.size > 1) {
                                                scope.launch { channelsListState.scrollToItem(0) }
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

        // 6. الشريط الجانبي لرفع الجودة (5 خيارات بنطاق -5 إلى +5 بأسهم اليمين واليسار)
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
                        val updated = enhancementConfig.copy(masterEnabled = !enhancementConfig.masterEnabled)
                        enhancementConfig = updated
                        playerEngine.applyLiveVisualEnhancement(updated)
                    }
                ) { Text(if (enhancementConfig.masterEnabled) "الحالة: محسن (اضغط للأصلي)" else "الحالة: أصلي (اضغط للتفعيل)") }

                @Composable
                fun stepButton(label: String, value: Int, onUpdate: (Int) -> Unit) {
                    val sign = if (value > 0) "+$value" else "$value"
                    Button(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown) {
                                    when (ev.key) {
                                        Key.DirectionRight -> {
                                            if (value < 5) onUpdate(value + 1)
                                            true
                                        }
                                        Key.DirectionLeft -> {
                                            if (value > -5) onUpdate(value - 1)
                                            true
                                        }
                                        else -> false
                                    }
                                } else false
                            },
                        colors = tvButtonColors,
                        onClick = {
                            val next = if (value >= 5) -5 else value + 1
                            onUpdate(next)
                        }
                    ) {
                        Text("$label:  ◀  $sign  ▶")
                    }
                }

                stepButton("التباين", enhancementConfig.contrastStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, contrastStep = v)
                    playerEngine.applyLiveVisualEnhancement(enhancementConfig)
                }
                stepButton("الألوان", enhancementConfig.saturationStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, saturationStep = v)
                    playerEngine.applyLiveVisualEnhancement(enhancementConfig)
                }
                stepButton("السطوع", enhancementConfig.brightnessStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, brightnessStep = v)
                    playerEngine.applyLiveVisualEnhancement(enhancementConfig)
                }
                stepButton("حرارة اللون", enhancementConfig.warmthStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, warmthStep = v)
                    playerEngine.applyLiveVisualEnhancement(enhancementConfig)
                }
                stepButton("الظلال", enhancementConfig.shadowStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, shadowStep = v)
                    playerEngine.applyLiveVisualEnhancement(enhancementConfig)
                }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        enhancementConfig = EnhancementConfig()
                        playerEngine.applyLiveVisualEnhancement(enhancementConfig)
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
                Text("إدارة المجموعات (اضغط للإخفاء/الإظهار)", color = Color(0xFF4CC9F0), fontSize = 15.sp)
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
                        ) {
                            Text("$mark  ${cat.name}", maxLines = 1)
                        }
                    }
                }
            }
        }

        // 8. شريط الإعدادات والاشتراك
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
                    text = "لإضافة اشتراك Xtream أو M3U أو الصوتيات، افتح من جوالك:",
                    color = Color.LightGray,
                    fontSize = 13.sp
                )
                Text(text = "http://$ip:8080", color = Color(0xFF80ED99), fontSize = 18.sp)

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
