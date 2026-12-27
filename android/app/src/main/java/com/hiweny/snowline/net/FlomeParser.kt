package com.hiweny.snowline.net

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 花简空间（flome.cool）图集解析 / 短视频解析的同款实现。
 *
 * 实现来源：花简空间 3.0.4 APK 从官方 bootstrap 配置
 * (/api/config/bootstrap-config -> /api/config/tools-script -> tools.js) 拉取的云端脚本。
 * 其中 export 的 parseAlbum / parseVideo 都走同一个函数：
 *
 *   POST http://47.99.158.118/video-crack/v2/parse
 *   Content-Type: application/x-www-form-urlencoded
 *   Accept: application/json, text/plain
 *   X-Requested-With: XMLHttpRequest
 *   body: content=<encodeURIComponent(分享链接)>
 *
 * 响应 { code:0, msg:"success", data:{ title, url(视频地址), cover, imageUrl:[...] } }
 *
 * 原脚本逻辑：先从输入文本里用 /https?:\/\/[^\s<>"“”‘’，。！；：（）【】、]+/gi 抽出链接并校验
 * （http/https、有 host、无 user/pass），再 POST；code != 0 抛 msg；data 非法抛「解析结果格式异常」；
 * 图集模式必须拿到 imageUrl；最后返回 { title, video, cover, images }。
 */
object FlomeParser {
    private const val ENDPOINT = "http://47.99.158.118/video-crack/v2/parse"

    data class Result(
        val title: String = "",
        val video: String = "",
        val cover: String = "",
        val images: List<String> = emptyList()
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val TAIL_RE = Regex("[.,!?;:)\\]}，。！？；：）】、]+$")
    private val URL_CHECK = Regex("^https?://[^\\s/]+", RegexOption.IGNORE_CASE)

    /** 与脚本 _0x562c62 一致：合法 http/https、有 hostname、不含账号密码 */
    private fun validUrl(s: String): String? {
        val t = s.trim()
        if (!URL_CHECK.containsMatchIn(t)) return null
        return try {
            val u = java.net.URI(t)
            val proto = u.scheme?.lowercase()
            if ((proto == "http" || proto == "https") && !u.host.isNullOrEmpty()
                && u.userInfo.isNullOrEmpty()
            ) t else null
        } catch (e: Exception) {
            // URI 对中文/非法字符很挑剔，退回到前缀判断
            if (t.startsWith("http://") || t.startsWith("https://")) {
                val host = t.substringAfter("://").substringBefore("/").substringBefore("?")
                if (host.isNotEmpty() && !host.contains("@")) t else null
            } else null
        }
    }

    /** 从分享文本里抽出第一个有效链接（与脚本 _0x5164ad 一致） */
    fun extractUrl(raw: String): String? {
        if (raw.isBlank()) return null
        val m = Regex("https?://[^\\s<>\"“”‘’，。！；：（）【】、]+", RegexOption.IGNORE_CASE)
            .findAll(raw)
        for (x in m) {
            val cleaned = x.value.replace(TAIL_RE, "")
            val ok = validUrl(cleaned)
            if (ok != null) return ok
        }
        return null
    }

    private fun str(o: JsonObject?, k: String): String {
        if (o == null) return ""
        val e = o.get(k) ?: return ""
        if (!e.isJsonPrimitive) return ""
        return try { e.asString } catch (e: Exception) { "" }
    }

    /** 解析入口。返回 null 表示解析失败（调用方可回退别的方案）。 */
    fun parse(raw: String): Result? {
        val url = extractUrl(raw) ?: return null
        val body = "content=" + URLEncoder.encode(url, "UTF-8")
        val req = Request.Builder()
            .url(ENDPOINT)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json, text/plain")
            .header("X-Requested-With", "XMLHttpRequest")
            .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaTypeOrNull()))
            .build()
        return try {
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return null
                val text = r.body?.string() ?: return null
                val root = JsonParser.parseString(text).asJsonObject
                val code = root.get("code")
                if (code == null || code.isJsonNull) return null
                val codeStr = try { code.asString } catch (e: Exception) { "" }
                if (codeStr != "0" && codeStr != "200") return null
                val data = root.get("data") ?: return null
                if (!data.isJsonObject) return null
                val d = data.asJsonObject

                val title = str(d, "title").trim()
                val video = validUrl(str(d, "url")) ?: ""
                val images = ArrayList<String>()
                val ia = d.get("imageUrl")
                if (ia != null && ia.isJsonArray) {
                    for (el in ia.asJsonArray) {
                        if (!el.isJsonPrimitive) continue
                        val v = try { validUrl(el.asString) } catch (e: Exception) { null }
                        if (v != null && !images.contains(v)) images.add(v)
                    }
                }
                var cover = validUrl(str(d, "cover")) ?: ""
                if (cover.isEmpty()) cover = images.firstOrNull() ?: ""
                if (video.isEmpty() && images.isEmpty()) return null
                Result(title, video, cover, images)
            }
        } catch (e: Exception) {
            null
        }
    }
}
