package com.tvi.player.data

import android.content.Context
import com.google.gson.Gson
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import java.net.Inet4Address
import java.net.NetworkInterface

data class TviBackupPayload(
    val audioM3uUrl: String = "",
    val sortMode: String = "AUTO",
    val hiddenCategoryIds: List<String> = emptyList(),
    val favoriteChannelIds: List<Int> = emptyList(),
    val hiddenChannelIds: List<Int> = emptyList(),
    val pinnedAudioIds: List<Int> = emptyList(),
    val audioDelays: List<AudioDelayEntity> = emptyList()
)

class LocalWebServer(
    private val context: Context,
    private val repository: PlaylistRepository,
    private val onDataSaved: () -> Unit
) : NanoHTTPD(8080) {

    private val gson = Gson()
    private val dao = TviDatabase.getInstance(context).dao()

    override fun serve(session: IHTTPSession): Response {
        // تحميل ملف النسخة الاحتياطية (JSON)
        if (session.uri == "/backup" && session.method == Method.GET) {
            val backupJson = runBlocking {
                val payload = TviBackupPayload(
                    audioM3uUrl = repository.getAudioM3uUrl(),
                    sortMode = repository.getSortMode(),
                    hiddenCategoryIds = dao.getHiddenCategoryIds(),
                    favoriteChannelIds = dao.getFavoriteChannelIds(),
                    hiddenChannelIds = dao.getHiddenChannelIds(),
                    pinnedAudioIds = dao.getPinnedAudioIds(),
                    audioDelays = dao.getAllAudioDelays()
                )
                gson.toJson(payload)
            }
            val resp = newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", backupJson)
            resp.addHeader("Content-Disposition", "attachment; filename=\"tvi_backup.json\"")
            return resp
        }

        if (session.method == Method.POST) {
            val files = HashMap<String, String>()
            runCatching { session.parseBody(files) }
            val params = session.parameters

            val type = params["type"]?.firstOrNull() ?: ""
            when (type) {
                "xtream" -> {
                    val host = params["host"]?.firstOrNull() ?: ""
                    val user = params["user"]?.firstOrNull() ?: ""
                    val pass = params["pass"]?.firstOrNull() ?: ""
                    if (host.isNotBlank() && user.isNotBlank()) {
                        repository.saveXtreamCredentials(host, user, pass)
                        onDataSaved()
                    }
                }
                "m3u" -> {
                    val m3u = params["m3u_url"]?.firstOrNull() ?: ""
                    if (m3u.isNotBlank()) {
                        repository.saveM3uUrl(m3u)
                        onDataSaved()
                    }
                }
                "audio" -> {
                    val audioUrl = params["audio_url"]?.firstOrNull() ?: ""
                    repository.saveAudioM3uUrl(audioUrl)
                }
                "restore" -> {
                    val jsonText = params["backup_json"]?.firstOrNull() ?: ""
                    if (jsonText.isNotBlank()) {
                        runCatching {
                            val payload = gson.fromJson(jsonText, TviBackupPayload::class.java)
                            repository.saveAudioM3uUrl(payload.audioM3uUrl)
                            repository.setSortMode(payload.sortMode)
                            runBlocking {
                                payload.hiddenCategoryIds.forEach { dao.setCategoryHidden(it, true) }
                                payload.favoriteChannelIds.forEach { dao.setChannelFavorite(it, true) }
                                payload.hiddenChannelIds.forEach { dao.setChannelHidden(it, true) }
                                payload.pinnedAudioIds.forEach { dao.setChannelPinnedAudio(it, true) }
                                payload.audioDelays.forEach { dao.saveAudioDelay(it) }
                            }
                            onDataSaved()
                        }
                    }
                }
            }
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", successHtml())
        }
        return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", setupHtml())
    }

    private fun setupHtml(): String = """
        <!DOCTYPE html><html lang="ar" dir="rtl"><head><meta charset="UTF-8">
        <meta name="viewport" content="width=device-width, initial-scale=1.0">
        <title>إعداد TVi</title>
        <style>
            body{font-family:sans-serif;background:#0d1117;color:#fff;padding:20px;max-width:480px;margin:auto}
            .card{background:#161b22;padding:16px;border-radius:12px;margin-bottom:16px;border:1px solid #30363d}
            h2{color:#4cc9f0;margin-top:0;font-size:18px}
            input,textarea{width:100%;padding:10px;margin:6px 0 12px;border-radius:8px;border:1px solid #30363d;background:#0d1117;color:#fff;box-sizing:border-box}
            button,a.btn{display:block;text-align:center;text-decoration:none;width:100%;padding:12px;background:#4cc9f0;color:#000;border:none;border-radius:8px;font-weight:bold;font-size:16px;box-sizing:border-box}
        </style></head><body>
        <h1 style="text-align:center;color:#4cc9f0">إعداد مشغل TVi</h1>

        <div class="card">
            <h2>1. إضافة اشتراك Xtream Codes (بث مباشر فقط)</h2>
            <form method="POST">
                <input type="hidden" name="type" value="xtream">
                <input name="host" placeholder="رابط السيرفر (مثال: http://line.example.com:80)" required>
                <input name="user" placeholder="اسم المستخدم (Username)" required>
                <input name="pass" placeholder="كلمة المرور (Password)" required>
                <button type="submit">حفظ وجلب القنوات</button>
            </form>
        </div>

        <div class="card">
            <h2>2. أو إضافة رابط M3U مباشر</h2>
            <form method="POST">
                <input type="hidden" name="type" value="m3u">
                <input name="m3u_url" placeholder="رابط ملف M3U" required>
                <button type="submit">حفظ وجلب القنوات</button>
            </form>
        </div>

        <div class="card">
            <h2>3. مصدر صوتيات خارجي (اختياري — مثل SatFamily)</h2>
            <form method="POST">
                <input type="hidden" name="type" value="audio">
                <input name="audio_url" value="${repository.getAudioM3uUrl()}" placeholder="رابط M3U للصوتيات (اختياري)">
                <button type="submit">حفظ رابط الصوتيات</button>
            </form>
        </div>

        <div class="card">
            <h2>4. النسخ الاحتياطي والاستعادة (المفضلة والمخفية والتوقيتات)</h2>
            <a class="btn" href="/backup" style="margin-bottom:12px;background:#80ed99">تحميل النسخة الاحتياطية (JSON)</a>
            <form method="POST">
                <input type="hidden" name="type" value="restore">
                <textarea name="backup_json" rows="4" placeholder="الصق محتوى ملف tvi_backup.json هنا للاستعادة..."></textarea>
                <button type="submit">استعادة النسخة الاحتياطية</button>
            </form>
        </div>
        </body></html>
    """.trimIndent()

    private fun successHtml(): String = """
        <!DOCTYPE html><html lang="ar" dir="rtl"><head><meta charset="UTF-8">
        <meta name="viewport" content="width=device-width, initial-scale=1.0">
        <style>body{font-family:sans-serif;background:#0d1117;color:#80ed99;text-align:center;padding:50px}</style>
        </head><body><h2>تم الحفظ بنجاح!</h2><p style="color:#fff">تم إرسال البيانات إلى الشاشة وتطبيقها فوراً.</p>
        <a href="/" style="color:#4cc9f0">العودة لصفحة الإعدادات</a></body></html>
    """.trimIndent()

    companion object {
        fun getLocalIpAddress(): String {
            return runCatching {
                NetworkInterface.getNetworkInterfaces().toList()
                    .flatMap { it.inetAddresses.toList() }
                    .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                    ?.hostAddress ?: "127.0.0.1"
            }.getOrDefault("127.0.0.1")
        }
    }
}
