package com.tvi.player.data

import android.content.Context
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class ExternalAudioChannel(
    val name: String,
    val url: String
)

class PlaylistRepository(private val context: Context) {
    private val db = TviDatabase.getInstance(context)
    private val prefs = context.getSharedPreferences("tvi_prefs", Context.MODE_PRIVATE)
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun saveXtreamCredentials(host: String, user: String, pass: String) {
        prefs.edit()
            .putString("mode", "xtream")
            .putString("host", host.trim().trimEnd('/'))
            .putString("user", user.trim())
            .putString("pass", pass.trim())
            .apply()
    }

    fun saveM3uUrl(m3uUrl: String) {
        prefs.edit()
            .putString("mode", "m3u")
            .putString("m3u_url", m3uUrl.trim())
            .apply()
    }

    fun saveAudioM3uUrl(audioUrl: String) {
        prefs.edit().putString("audio_m3u_url", audioUrl.trim()).apply()
    }

    fun getAudioM3uUrl(): String = prefs.getString("audio_m3u_url", "") ?: ""

    fun getSortMode(): String = prefs.getString("sort_mode", "AUTO") ?: "AUTO"

    fun setSortMode(mode: String) {
        prefs.edit().putString("sort_mode", mode).apply()
    }

    fun saveLastChannel(streamId: Int, categoryId: String?) {
        prefs.edit()
            .putInt("last_channel_id", streamId)
            .putString("last_category_id", categoryId)
            .apply()
    }

    fun getLastChannelId(): Int = prefs.getInt("last_channel_id", -1)

    fun getLastCategoryId(): String? = prefs.getString("last_category_id", null)

    // جلب قائمة الصوتيات الخارجية (مثل SatFamily M3U)
    suspend fun fetchExternalAudioChannels(): List<ExternalAudioChannel> = withContext(Dispatchers.IO) {
        val url = getAudioM3uUrl()
        if (url.isBlank()) return@withContext emptyList()
        runCatching {
            val content = fetchText(url)
            val result = mutableListOf<ExternalAudioChannel>()
            var currentName = "صوت خارجي"
            for (line in content.lines()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("#EXTINF")) {
                    currentName = trimmed.substringAfterLast(",", "صوت خارجي").trim()
                } else if (trimmed.startsWith("http")) {
                    result.add(ExternalAudioChannel(currentName, trimmed))
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    suspend fun syncCurrentSubscription(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val mode = prefs.getString("mode", "") ?: ""
            when (mode) {
                "xtream" -> {
                    val host = prefs.getString("host", "") ?: ""
                    val user = prefs.getString("user", "") ?: ""
                    val pass = prefs.getString("pass", "") ?: ""
                    syncXtreamLiveOnly(host, user, pass)
                }
                "m3u" -> {
                    val url = prefs.getString("m3u_url", "") ?: ""
                    syncM3uLiveOnly(url)
                }
                else -> 0
            }
        }
    }

    private suspend fun syncXtreamLiveOnly(host: String, user: String, pass: String): Int {
        val catUrl = "$host/player_api.php?username=$user&password=$pass&action=get_live_categories"
        val streamsUrl = "$host/player_api.php?username=$user&password=$pass&action=get_live_streams"

        val catJson = fetchText(catUrl)
        val catArray = JsonParser.parseString(catJson).asJsonArray
        val categories = mutableListOf<CategoryEntity>()
        catArray.forEachIndexed { index, el ->
            val obj = el.asJsonObject
            categories.add(
                CategoryEntity(
                    categoryId = obj.get("category_id")?.asString ?: "0",
                    name = obj.get("category_name")?.asString ?: "عام",
                    serverOrder = index
                )
            )
        }

        val streamsJson = fetchText(streamsUrl)
        val streamArray = JsonParser.parseString(streamsJson).asJsonArray
        val channels = mutableListOf<ChannelEntity>()
        val maxLimit = minOf(streamArray.size(), 55000)

        for (i in 0 until maxLimit) {
            val obj = streamArray[i].asJsonObject
            val streamId = obj.get("stream_id")?.asInt ?: continue
            val name = obj.get("name")?.asString ?: "قناة $streamId"
            val catId = obj.get("category_id")?.asString ?: "0"
            val url = "$host/live/$user/$pass/$streamId.ts"
            channels.add(
                ChannelEntity(
                    streamId = streamId,
                    name = name,
                    streamUrl = url,
                    categoryId = catId,
                    serverOrder = i,
                    manualOrder = i
                )
            )
        }

        db.dao().clearCategories()
        db.dao().clearChannels()
        db.dao().insertCategories(categories)
        channels.chunked(1000).forEach { batch -> db.dao().insertChannels(batch) }
        return channels.size
    }

    private suspend fun syncM3uLiveOnly(m3uUrl: String): Int {
        val content = fetchText(m3uUrl)
        val lines = content.lines()
        val catMap = LinkedHashMap<String, CategoryEntity>()
        val channels = mutableListOf<ChannelEntity>()

        var currentName = ""
        var currentGroup = "عام"
        var index = 0

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXTINF")) {
                currentName = trimmed.substringAfterLast(",", "قناة").trim()
                val groupMatch = Regex("""group-title="([^"]*)"""").find(trimmed)
                currentGroup = groupMatch?.groupValues?.get(1)?.ifBlank { "عام" } ?: "عام"
            } else if (trimmed.startsWith("http")) {
                val lower = trimmed.lowercase()
                if (lower.contains("/movie/") || lower.contains("/series/") ||
                    lower.endsWith(".mp4") || lower.endsWith(".mkv")) {
                    continue
                }
                if (channels.size >= 55000) break

                val catId = currentGroup.hashCode().toString()
                if (!catMap.containsKey(catId)) {
                    catMap[catId] = CategoryEntity(catId, currentGroup, catMap.size)
                }
                channels.add(
                    ChannelEntity(
                        streamId = index + 1,
                        name = currentName,
                        streamUrl = trimmed,
                        categoryId = catId,
                        serverOrder = index,
                        manualOrder = index
                    )
                )
                index++
            }
        }

        db.dao().clearCategories()
        db.dao().clearChannels()
        db.dao().insertCategories(catMap.values.toList())
        channels.chunked(1000).forEach { batch -> db.dao().insertChannels(batch) }
        return channels.size
    }

    private fun fetchText(url: String): String {
        val request = Request.Builder().url(url).header("User-Agent", "TVi-Player/1.4").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            return response.body?.string() ?: ""
        }
    }
}
