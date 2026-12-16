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
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.tvi.player.data.AudioDelayEntity
import com.tvi.player.data.CategoryEntity
import com.tvi.player.data.ChannelEntity
import com.tvi.player.data.ExternalAudioChannel
import com.tvi.player.data.LocalWebServer
import com.tvi.player.data.PlaylistRepository
import com.tvi.player.data.TviDatabase
import com.tvi.player.player.AudioTrackOption
import com.tvi.player.player.EnhancementConfig
import com.tvi.player.player.StreamHudInfo
import com.tvi.player.player.TviPlayerEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val FAVORITES_CAT_ID = "__FAVORITES__"
private const val HIDDEN_CAT_ID = "__HIDDEN__"

enum class ActivePanel {
    NONE, CHANNELS, ENHANCEMENT, AUDIO_SYNC, MANAGE_CATEGORIES, MANAGE_AUDIO_CHANNELS, SETTINGS, DIRECT_INPUT
}

enum class AudioSourceTab { INTERNAL, EXTERNAL_M3U, PINNED_CHANNELS }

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
    var channelSearchQuery by remember { mutableStateOf("") }

    // القناة المحددة بالضغط المطول (لإظهار خياري المفضلة أو الإخفاء)
    var channelActionTarget by remember { mutableStateOf<ChannelEntity?>(null) }

    var currentChannelId by remember { mutableStateOf<Int?>(null) }
    var currentChannelName by remember { mutableStateOf("TVi — أضف اشتراكك من الإعدادات") }
    var sortMode by remember { mutableStateOf(repository.getSortMode()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    var audioTab by remember { mutableStateOf(AudioSourceTab.INTERNAL) }
    var audioTracks by remember { mutableStateOf<List<AudioTrackOption>>(emptyList()) }
    var externalAudioChannels by remember { mutableStateOf<List<ExternalAudioChannel>>(emptyList()) }
    var pinnedAudioChannels by remember { mutableStateOf<List<ChannelEntity>>(emptyList()) }
    var audioManageQuery by remember { mutableStateOf("") }
    var audioManageResults by remember { mutableStateOf<List<ChannelEntity>>(emptyList()) }

    var activeExternalAudioUrl by remember { mutableStateOf<String?>(null) }
    var activeExternalAudioName by remember { mutableStateOf<String?>(null) }
    var audioDelayMs by remember { mutableStateOf(0L) }

    var hasAutoPlayed by remember { mutableStateOf(false) }
    var lastBackPressTime by remember { mutableStateOf(0L) }

    var inputHost by remember { mutableStateOf("") }
    var inputUser by remember { mutableStateOf("") }
    var inputPass by remember { mutableStateOf("") }
    var inputM3u by remember { mutableStateOf("") }

    val rootFocus = remember { FocusRequester() }
    val controlsFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }
    val dialogFocus = remember { FocusRequester() }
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
        activeExternalAudioUrl = null
        activeExternalAudioName = null
        audioDelayMs = 0L
        repository.saveLastChannel(ch.streamId, selectedCategoryId)
        playerEngine.play(ch.streamUrl, enhancementConfig)
    }

    fun updateAudioDelay(newDelayMs: Long) {
        val clamped = newDelayMs.coerceIn(0L, 60000L)
        audioDelayMs = clamped
        playerEngine.setAudioDelayMs(clamped)
        activeExternalAudioUrl?.let { url ->
            scope.launch { dao.saveAudioDelay(AudioDelayEntity(url, clamped)) }
        }
    }

    fun attachExternalAudioSource(name: String, url: String) {
        scope.launch {
            val savedDelay = dao.getAudioDelay(url) ?: 0L
            activeExternalAudioUrl = url
            activeExternalAudioName = name
            audioDelayMs = savedDelay
            playerEngine.attachExternalAudio(url, savedDelay)
            showTempMessage("تم ربط الصوت: $name (${savedDelay / 1000.0}ث)")
        }
    }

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
        visibleCategories = dao.getVisibleCategories(sortMode)
        allCategories = dao.getAllCategories()
        pinnedAudioChannels = dao.getPinnedAudioChannels()

        if (selectedCategoryId == null ||
            (selectedCategoryId != FAVORITES_CAT_ID &&
                selectedCategoryId != HIDDEN_CAT_ID &&
                visibleCategories.none { it.categoryId == selectedCategoryId })) {
            selectedCategoryId = visibleCategories.firstOrNull()?.categoryId ?: FAVORITES_CAT_ID
        }

        channels = when {
            channelSearchQuery.isNotBlank() -> dao.searchChannels(channelSearchQuery.trim())
            selectedCategoryId == FAVORITES_CAT_ID -> dao.getFavoriteChannels()
            selectedCategoryId == HIDDEN_CAT_ID -> dao.getHiddenChannels()
            else -> {
                val catId = selectedCategoryId
                if (catId != null) dao.getChannelsByCategory(catId, sortMode) else emptyList()
            }
        }
    }

    LaunchedEffect(syncTrigger) {
        loadData()
        if (syncTrigger > 0) showTempMessage("تم تحديث القنوات بنجاح")
        if (!hasAutoPlayed && channels.isNotEmpty() && selectedCategoryId != HIDDEN_CAT_ID) {
            hasAutoPlayed = true
            val lastId = repository.getLastChannelId()
            val idx = channels.indexOfFirst { it.streamId == lastId }.takeIf { it >= 0 } ?: 0
            playChannel(channels[idx], idx)
        }
    }

    LaunchedEffect(selectedCategoryId, sortMode, channelSearchQuery) {
        loadData()
    }

    LaunchedEffect(audioManageQuery, activePanel) {
        if (activePanel == ActivePanel.MANAGE_AUDIO_CHANNELS) {
            audioManageResults = if (audioManageQuery.isNotBlank()) {
                dao.searchChannels(audioManageQuery.trim())
            } else {
                dao.getPinnedAudioChannels()
            }
        }
    }

    LaunchedEffect(channelActionTarget) {
        if (channelActionTarget != null) {
            delay(80)
            runCatching { dialogFocus.requestFocus() }
        }
    }

    LaunchedEffect(activePanel) {
        if (activePanel == ActivePanel.CHANNELS && channels.isNotEmpty()) {
            val playingIdx = channels.indexOfFirst { it.streamId == currentChannelId }.takeIf { it >= 0 } ?: 0
            channelsListState.scrollToItem(playingIdx)
            delay(120)
            runCatching { playingChannelFocus.requestFocus() }
        } else if (activePanel == ActivePanel.AUDIO_SYNC) {
            audioTracks = playerEngine.getAudioTracks()
            externalAudioChannels = repository.fetchExternalAudioChannels()
            pinnedAudioChannels = dao.getPinnedAudioChannels()
        }
    }

    BackHandler(enabled = true) {
        if (channelActionTarget != null) {
            channelActionTarget = null
        } else if (activePanel == ActivePanel.DIRECT_INPUT ||
            activePanel == ActivePanel.MANAGE_CATEGORIES ||
            activePanel == ActivePanel.MANAGE_AUDIO_CHANNELS) {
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
                            if (channels.isNotEmpty() && selectedCategoryId != HIDDEN_CAT_ID) {
                                val curIdx = channels.indexOfFirst { it.streamId == currentChannelId }
                                val nextIdx = if (curIdx <= 0) channels.lastIndex else curIdx - 1
                                playChannel(channels[nextIdx], nextIdx)
                                showTempMessage("${nextIdx + 1} | ${channels[nextIdx].name}", 1500)
                            }
                            true
                        }
                        Key.DirectionDown, Key.ChannelDown -> {
                            if (channels.isNotEmpty() && selectedCategoryId != HIDDEN_CAT_ID) {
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
        // 1. سطح عرض الفيديو (Media3 PlayerView)
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).also { view ->
                    playerEngine.attachPlayerView(view)
                }
            }
        )

        // 2. شريط معلومات البث الحي (HUD)
        if (showHud) {
            LiveHudOverlay(
                channelName = currentChannelName,
                playerEngine = playerEngine,
                modifier = Modifier.align(Alignment.TopStart)
            )
        }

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
                    onClick = { activePanel = ActivePanel.AUDIO_SYNC }
                ) { Text("الصوتيات والمزامنة") }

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

        // 4. قائمة القنوات الجانبية (أول مجموعة المفضلة، وآخر مجموعة القنوات المخفية)
        if (activePanel == ActivePanel.CHANNELS) {
            Row(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxHeight()
                    .fillMaxWidth(0.50f)
                    .background(Color(0xE60B0F14))
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // عمود المجموعات
                Column(modifier = Modifier.weight(0.40f).fillMaxHeight()) {
                    Text("المجموعات (◀ للأولى)", color = Color(0xFF4CC9F0), fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    LazyColumn(
                        state = categoriesListState,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // أول مجموعة: القنوات المفضلة
                        item {
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(firstCategoryFocus)
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp) {
                                            scope.launch {
                                                categoriesListState.scrollToItem(visibleCategories.size + 1)
                                                delay(70)
                                                runCatching { lastCategoryFocus.requestFocus() }
                                            }
                                            true
                                        } else false
                                    },
                                colors = if (selectedCategoryId == FAVORITES_CAT_ID) playingChannelColors else tvButtonColors,
                                onClick = {
                                    channelSearchQuery = ""
                                    selectedCategoryId = FAVORITES_CAT_ID
                                }
                            ) { Text("★ المفضلة") }
                        }

                        // المجموعات الظاهرة
                        itemsIndexed(visibleCategories, key = { _, c -> c.categoryId }) { _, cat ->
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionLeft) {
                                            scope.launch {
                                                categoriesListState.scrollToItem(0)
                                                delay(70)
                                                runCatching { firstCategoryFocus.requestFocus() }
                                            }
                                            true
                                        } else false
                                    },
                                colors = if (selectedCategoryId == cat.categoryId) playingChannelColors else tvButtonColors,
                                onClick = {
                                    channelSearchQuery = ""
                                    selectedCategoryId = cat.categoryId
                                }
                            ) { Text(cat.name, maxLines = 1) }
                        }

                        // آخر مجموعة: القنوات المخفية لإعادتها في أي وقت
                        item {
                            Button(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(lastCategoryFocus)
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown) {
                                            if (ev.key == Key.DirectionLeft || ev.key == Key.DirectionDown) {
                                                scope.launch {
                                                    categoriesListState.scrollToItem(0)
                                                    delay(70)
                                                    runCatching { firstCategoryFocus.requestFocus() }
                                                }
                                                return@onPreviewKeyEvent true
                                            }
                                        }
                                        false
                                    },
                                colors = if (selectedCategoryId == HIDDEN_CAT_ID) playingChannelColors else tvButtonColors,
                                onClick = {
                                    channelSearchQuery = ""
                                    selectedCategoryId = HIDDEN_CAT_ID
                                }
                            ) { Text("القنوات المخفية") }
                        }
                    }
                }

                // عمود القنوات المرقم + البحث
                Column(modifier = Modifier.weight(0.60f).fillMaxHeight()) {
                    BasicTextField(
                        value = channelSearchQuery,
                        onValueChange = { channelSearchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                        cursorBrush = SolidColor(Color(0xFF4CC9F0)),
                        decorationBox = { inner ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF1F2937), RoundedCornerShape(6.dp))
                                    .border(1.dp, Color(0xFF4CC9F0), RoundedCornerShape(6.dp))
                                    .padding(horizontal = 10.dp, vertical = 7.dp)
                            ) {
                                if (channelSearchQuery.isEmpty()) {
                                    Text("بحث في القنوات...", color = Color.Gray, fontSize = 13.sp)
                                }
                                inner()
                            }
                        }
                    )
                    Spacer(Modifier.height(6.dp))
                    Text("القنوات (${channels.size}) — ضغط مطول للخيارات", color = Color(0xFF80ED99), fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))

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
                                    if (ch.isHidden) {
                                        // في قائمة القنوات المخفية، الضغط يفتح خيار إعادتها
                                        channelActionTarget = ch
                                    } else {
                                        playChannel(ch, index)
                                        activePanel = ActivePanel.NONE
                                        showControls = false
                                    }
                                },
                                onLongClick = {
                                    channelActionTarget = ch
                                }
                            ) {
                                val playMark = if (isPlaying) "▶ " else ""
                                val favMark = if (ch.isFavorite) "★ " else ""
                                Text("$playMark$favMark${index + 1} | ${ch.name}", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }

        // نافذة خيارات الضغط المطول على القناة (المفضلة / الإخفاء)
        channelActionTarget?.let { target ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .width(340.dp)
                        .background(Color(0xFF111827), RoundedCornerShape(12.dp))
                        .border(1.dp, Color(0xFF4CC9F0), RoundedCornerShape(12.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(target.name, color = Color(0xFF4CC9F0), fontSize = 16.sp, maxLines = 1)

                    Button(
                        modifier = Modifier.fillMaxWidth().focusRequester(dialogFocus),
                        colors = tvButtonColors,
                        onClick = {
                            scope.launch {
                                val newFav = !target.isFavorite
                                dao.setChannelFavorite(target.streamId, newFav)
                                channelActionTarget = null
                                loadData()
                                showTempMessage(
                                    if (newFav) "تمت الإضافة للمفضلة ★" else "تمت الإزالة من المفضلة",
                                    1800
                                )
                            }
                        }
                    ) {
                        Text(if (target.isFavorite) "إزالة من المفضلة" else "إضافة إلى المفضلة ★")
                    }

                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        colors = tvButtonColors,
                        onClick = {
                            scope.launch {
                                val newHidden = !target.isHidden
                                dao.setChannelHidden(target.streamId, newHidden)
                                channelActionTarget = null
                                loadData()
                                showTempMessage(
                                    if (newHidden) "تم إخفاء القناة (تجدها في القنوات المخفية)" else "تمت إعادة إظهار القناة ✓",
                                    2000
                                )
                            }
                        }
                    ) {
                        Text(if (target.isHidden) "إعادة إظهار القناة ✓" else "إخفاء القناة")
                    }

                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        colors = tvButtonColors,
                        onClick = { channelActionTarget = null }
                    ) { Text("إلغاء") }
                }
            }
        }

        // 5. شريط الصوتيات والمزامنة
        if (activePanel == ActivePanel.AUDIO_SYNC) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.36f)
                    .background(Color(0xEB0D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("الصوتيات والمزامنة", color = Color(0xFF4CC9F0), fontSize = 16.sp)

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        modifier = Modifier.weight(1f).focusRequester(panelFocus),
                        colors = if (audioTab == AudioSourceTab.INTERNAL) playingChannelColors else tvButtonColors,
                        onClick = { audioTab = AudioSourceTab.INTERNAL }
                    ) { Text("القناة", fontSize = 12.sp) }

                    Button(
                        modifier = Modifier.weight(1f),
                        colors = if (audioTab == AudioSourceTab.EXTERNAL_M3U) playingChannelColors else tvButtonColors,
                        onClick = { audioTab = AudioSourceTab.EXTERNAL_M3U }
                    ) { Text("SatFamily", fontSize = 12.sp) }

                    Button(
                        modifier = Modifier.weight(1f),
                        colors = if (audioTab == AudioSourceTab.PINNED_CHANNELS) playingChannelColors else tvButtonColors,
                        onClick = { audioTab = AudioSourceTab.PINNED_CHANNELS }
                    ) { Text("قنواتي الصوتية", fontSize = 11.sp) }
                }

                if (activeExternalAudioUrl != null) {
                    val delaySec = audioDelayMs / 1000.0
                    Text(
                        text = "المعلق النشط: ${activeExternalAudioName ?: ""}",
                        color = Color(0xFF80ED99),
                        fontSize = 13.sp,
                        maxLines = 1
                    )
                    Button(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown) {
                                    when (ev.key) {
                                        Key.DirectionRight -> { updateAudioDelay(audioDelayMs + 250); true }
                                        Key.DirectionLeft -> { updateAudioDelay(audioDelayMs - 250); true }
                                        else -> false
                                    }
                                } else false
                            },
                        colors = tvButtonColors,
                        onClick = { updateAudioDelay(0L) }
                    ) {
                        Text("التأخير (يمين/يسار 0.25ث):  ◀  +${String.format("%.2f", delaySec)}ث  ▶")
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(modifier = Modifier.weight(1f), colors = tvButtonColors, onClick = { updateAudioDelay(audioDelayMs - 5000) }) { Text("-5ث", fontSize = 12.sp) }
                        Button(modifier = Modifier.weight(1f), colors = tvButtonColors, onClick = { updateAudioDelay(audioDelayMs - 1000) }) { Text("-1ث", fontSize = 12.sp) }
                        Button(modifier = Modifier.weight(1f), colors = tvButtonColors, onClick = { updateAudioDelay(audioDelayMs + 1000) }) { Text("+1ث", fontSize = 12.sp) }
                        Button(modifier = Modifier.weight(1f), colors = tvButtonColors, onClick = { updateAudioDelay(audioDelayMs + 5000) }) { Text("+5ث", fontSize = 12.sp) }
                    }

                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        colors = tvButtonColors,
                        onClick = {
                            activeExternalAudioUrl = null
                            activeExternalAudioName = null
                            audioDelayMs = 0L
                            playerEngine.resetToOriginalAudio()
                            showTempMessage("تم الرجوع للصوت الأصلي")
                        }
                    ) { Text("العودة للصوت الأصلي") }
                }

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    when (audioTab) {
                        AudioSourceTab.INTERNAL -> {
                            if (audioTracks.isEmpty()) {
                                item { Text("لا توجد مسارات صوتية إضافية في هذه القناة", color = Color.LightGray, fontSize = 13.sp) }
                            } else {
                                itemsIndexed(audioTracks) { _, track ->
                                    val isSelected = track.isSelected && activeExternalAudioUrl == null
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = if (isSelected) playingChannelColors else tvButtonColors,
                                        onClick = {
                                            playerEngine.selectAudioTrack(track)
                                            audioTracks = playerEngine.getAudioTracks()
                                            showTempMessage("تم اختيار: ${track.name}", 1500)
                                        }
                                    ) { Text(if (isSelected) "✓ ${track.name}" else track.name, maxLines = 1) }
                                }
                            }
                        }
                        AudioSourceTab.EXTERNAL_M3U -> {
                            if (externalAudioChannels.isEmpty()) {
                                item { Text("أضف رابط M3U للصوتيات من الإعدادات ليظهر هنا.", color = Color.LightGray, fontSize = 13.sp) }
                            } else {
                                itemsIndexed(externalAudioChannels) { _, ext ->
                                    val isSelected = ext.url == activeExternalAudioUrl
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = if (isSelected) playingChannelColors else tvButtonColors,
                                        onClick = { attachExternalAudioSource(ext.name, ext.url) }
                                    ) { Text(if (isSelected) "✓ ${ext.name}" else ext.name, maxLines = 1) }
                                }
                            }
                        }
                        AudioSourceTab.PINNED_CHANNELS -> {
                            if (pinnedAudioChannels.isEmpty()) {
                                item {
                                    Text(
                                        "لم تضف قنوات صوتية ثابتة بعد. أضفها من الإعدادات > القنوات الصوتية الثابتة.",
                                        color = Color.LightGray,
                                        fontSize = 13.sp
                                    )
                                }
                            } else {
                                itemsIndexed(pinnedAudioChannels, key = { _, c -> c.streamId }) { _, ch ->
                                    val isSelected = ch.streamUrl == activeExternalAudioUrl
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors = if (isSelected) playingChannelColors else tvButtonColors,
                                        onClick = { attachExternalAudioSource(ch.name, ch.streamUrl) }
                                    ) { Text(if (isSelected) "✓ ${ch.name}" else ch.name, maxLines = 1) }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 6. الشريط الجانبي لرفع الجودة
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
                Text("رفع الجودة (GPU مباشر)", color = Color(0xFF4CC9F0), fontSize = 15.sp)

                Button(
                    modifier = Modifier.fillMaxWidth().focusRequester(panelFocus),
                    colors = if (enhancementConfig.masterEnabled) playingChannelColors else tvButtonColors,
                    onClick = {
                        enhancementConfig = enhancementConfig.copy(masterEnabled = !enhancementConfig.masterEnabled)
                        playerEngine.applyGpuEnhancements(enhancementConfig)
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
                    playerEngine.applyGpuEnhancements(enhancementConfig)
                }
                stepButton("الألوان", enhancementConfig.saturationStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, saturationStep = v)
                    playerEngine.applyGpuEnhancements(enhancementConfig)
                }
                stepButton("السطوع", enhancementConfig.brightnessStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, brightnessStep = v)
                    playerEngine.applyGpuEnhancements(enhancementConfig)
                }
                stepButton("حرارة اللون", enhancementConfig.warmthStep) { v ->
                    enhancementConfig = enhancementConfig.copy(masterEnabled = true, warmthStep = v)
                    playerEngine.applyGpuEnhancements(enhancementConfig)
                }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = {
                        enhancementConfig = EnhancementConfig()
                        playerEngine.applyGpuEnhancements(enhancementConfig)
                    }
                ) { Text("استعادة الافتراضي") }
            }
        }

        // 7. إدارة القنوات الصوتية الثابتة (بحث كامل بدون حد 100)
        if (activePanel == ActivePanel.MANAGE_AUDIO_CHANNELS) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .fillMaxWidth(0.38f)
                    .background(Color(0xEB0D1117))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("القنوات الصوتية الثابتة (${audioManageResults.size})", color = Color(0xFF4CC9F0), fontSize = 15.sp)

                BasicTextField(
                    value = audioManageQuery,
                    onValueChange = { audioManageQuery = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 14.sp),
                    cursorBrush = SolidColor(Color(0xFF4CC9F0)),
                    modifier = Modifier.focusRequester(panelFocus),
                    decorationBox = { inner ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1F2937), RoundedCornerShape(6.dp))
                                .border(1.dp, Color(0xFF4CC9F0), RoundedCornerShape(6.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            if (audioManageQuery.isEmpty()) {
                                Text("اكتب اسم القناة (مثل: beIN أو Starz)...", color = Color.Gray, fontSize = 13.sp)
                            }
                            inner()
                        }
                    }
                )

                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(audioManageResults, key = { _, ch -> ch.streamId }) { _, ch ->
                        val mark = if (ch.isPinnedAudio) "[ ✓ ]" else "[ + ]"
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            colors = if (ch.isPinnedAudio) playingChannelColors else tvButtonColors,
                            onClick = {
                                scope.launch {
                                    dao.setChannelPinnedAudio(ch.streamId, !ch.isPinnedAudio)
                                    pinnedAudioChannels = dao.getPinnedAudioChannels()
                                    audioManageResults = if (audioManageQuery.isNotBlank()) {
                                        dao.searchChannels(audioManageQuery.trim())
                                    } else {
                                        pinnedAudioChannels
                                    }
                                }
                            }
                        ) { Text("$mark  ${ch.name}", maxLines = 1) }
                    }
                }
            }
        }

        // 8. إدارة المجموعات (✓ ظاهرة / X مخفية)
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

        // 9. شاشة الإدخال المباشر للاشتراك داخل التطبيق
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

        // 10. شريط الإعدادات والاشتراك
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
                            .size(115.dp)
                            .background(Color.White, RoundedCornerShape(8.dp))
                            .padding(6.dp)
                    )
                }
                Text(text = setupUrl, color = Color(0xFF80ED99), fontSize = 14.sp)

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
                    Text("ترتيب القنوات والمجموعات: $label")
                }

                Button(
                    modifier = Modifier.fillMaxWidth(),
                    colors = tvButtonColors,
                    onClick = { activePanel = ActivePanel.MANAGE_AUDIO_CHANNELS }
                ) { Text("القنوات الصوتية الثابتة (بحث)") }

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
