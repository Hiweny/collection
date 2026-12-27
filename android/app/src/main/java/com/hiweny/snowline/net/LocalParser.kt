package com.hiweny.snowline.net

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * 花简空间「公众号解析」同款的原生抓取实现（对应其 Lp1c 类）：
 * 抓 mp.weixin.qq.com 文章页 HTML → 校验安全验证页 → 正则提标题/作者/封面/正文图片。
 * 图集解析 / 短视频解析不在这里（走 FlomeParser 的 video-crack 接口）。
 */
object LocalParser {

    data class Parsed(
        val title: String = "",
        val author: String = "",
        val cover: String = "",
        val images: List<String> = emptyList(),
        val video: String = ""
    )

    private const val UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
    private const val UA_PC =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    /** 短链展开（跟随 302，拿到最终 URL） */
    fun expandShort(url: String): String {
        return try {
            val req = Request.Builder().url(url).header("User-Agent", UA).build()
            client.newCall(req).execute().use { it.request.url.toString() }
        } catch (e: Exception) {
            ""
        }
    }

    private fun fetch(url: String, referer: String = ""): String {
        val b = Request.Builder().url(url).header("User-Agent", UA)
            .header("Accept", "text/html,application/xhtml+xml,application/json,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
        if (referer.isNotEmpty()) b.header("Referer", referer)
        client.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}")
            return r.body?.string().orEmpty()
        }
    }

    // ---------------- 通用工具 ----------------

    /** 从 start 位置的 '{' 开始做括号配平（跳过字符串/转义），返回匹配到的完整 JSON 文本 */
    private fun balanced(html: String, startBrace: Int): String? {
        if (startBrace < 0 || startBrace >= html.length || html[startBrace] != '{') return null
        var depth = 0
        var inStr = false
        var esc = false
        var i = startBrace
        while (i < html.length) {
            val c = html[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return html.substring(startBrace, i + 1)
                    }
                }
            }
            i++
        }
        return null
    }

    private fun jsonAfter(html: String, marker: String): String? {
        val i = html.indexOf(marker)
        if (i < 0) return null
        val j = html.indexOf('{', i)
        if (j < 0) return null
        return balanced(html, j)
    }

    private fun str(o: JsonObject?, k: String): String {
        if (o == null) return ""
        val e: JsonElement = o.get(k) ?: return ""
        if (e.isJsonNull || !e.isJsonPrimitive) return ""
        return try { e.asString } catch (e: Exception) { "" }
    }

    private fun urlList(o: JsonObject?, k: String): List<String> {
        if (o == null) return emptyList()
        val e = o.get(k) ?: return emptyList()
        if (!e.isJsonArray) return emptyList()
        return e.asJsonArray.mapNotNull {
            if (it.isJsonPrimitive) it.asString else null
        }.filter { it.startsWith("http") }
    }

    private fun unescapeHtml(s: String): String =
        s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")

    private fun metaContent(html: String, prop: String): String {
        val re1 = Regex("<meta[^>]+(?:property|name)=[\"']" + Regex.escape(prop) + "[\"'][^>]+content=[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
        re1.find(html)?.let { return unescapeHtml(it.groupValues[1]).trim() }
        val re2 = Regex("<meta[^>]+content=[\"']([^\"']*)[\"'][^>]+(?:property|name)=[\"']" + Regex.escape(prop) + "[\"']", RegexOption.IGNORE_CASE)
        re2.find(html)?.let { return unescapeHtml(it.groupValues[1]).trim() }
        return ""
    }

    // ---------------- 微信公众号（照花简空间原生 Lp1c 的实现） ----------------

    private val WX_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.6478.133 Mobile Safari/537.36"

    private val WX_VERIFY = listOf(
        "wappoc_appmsgcaptcha", "secitptpage/verifysession", "id=\"js_verify\"",
        "id='js_verify'", "当前环境异常", "请完成安全验证", "完成验证后即可继续访问"
    )
    private val WX_TAIL = listOf(
        "id=\"js_article_bottom_bar\"", "id='js_article_bottom_bar'", "<script",
        "id=\"content_bottom_area\"", "id='content_bottom_area'",
        "id=\"js_pc_qr_code\"", "id='js_pc_qr_code'"
    )
    private val WX_TITLE_RE1 = Regex("<([a-z0-9]+)\\b[^>]*\\bid\\s*=\\s*['\"]activity-name['\"][^>]*>([\\s\\S]*?)</\\1>", RegexOption.IGNORE_CASE)
    private val WX_TITLE_RE2 = Regex("<([a-z0-9]+)\\b[^>]*\\bid\\s*=\\s*['\"]js_name['\"][^>]*>([\\s\\S]*?)</\\1>", RegexOption.IGNORE_CASE)
    private val WX_TITLE_RE3 = Regex("<title\\b[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
    private val WX_MSG_TITLE = Regex("(?:^|[;\\s,])(?:var\\s+)?msg_title\\s*=\\s*(?:htmlDecode\\s*\\(\\s*)?(['\"])((?:\\\\.|(?!\\1)[^\\\\\\r\\n])*)\\1")
    private val WX_NICK = Regex("(?:^|[;\\s,])(?:var\\s+)?nickname\\s*=\\s*(?:htmlDecode\\s*\\(\\s*)?(['\"])((?:\\\\.|(?!\\1)[^\\\\\\r\\n])*)\\1")
    private val WX_COVER1 = Regex("(?:^|[;\\s,])(?:var\\s+)?msg_cdn_url\\s*=\\s*(['\"])((?:\\\\.|(?!\\1)[^\\\\\\r\\n])+)\\1")
    private val WX_COVER2 = Regex("cdn_url_235_1\\s*[:=]\\s*(['\"])((?:\\\\.|(?!\\1)[^\\\\\\r\\n])+)\\1")
    private val WX_COVER3 = Regex("cdn_url_1_1\\s*[:=]\\s*(['\"])((?:\\\\.|(?!\\1)[^\\\\\\r\\n])+)\\1")
    private val WX_IMG_TAG = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val WX_ATTR_SRC = Regex("(?<![a-zA-Z0-9_-])data-src\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))", RegexOption.IGNORE_CASE)
    private val WX_ATTR_SRC2 = Regex("(?<![a-zA-Z0-9_-])src\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))", RegexOption.IGNORE_CASE)
    private val WX_BG_URL = Regex("background(?:-image)?\\s*:[^;\"'<>]*?url\\(\\s*(?:&quot;|['\"])?([^)\"'<>]+?)(?:&quot;|['\"])?\\s*\\)", RegexOption.IGNORE_CASE)
    private val WX_PIC_PAGE = Regex("picture_page_info_list\\s*[:=]\\s*\\[")
    private val WX_CDN_URL = Regex("['\"]?cdn_url['\"]?\\s*:\\s*(['\"])((?:\\\\.|(?!\\1)[^\\\\\\r\\n])+)\\1")
    private val WX_ESC_X = Regex("\\\\x([0-9a-fA-F]{2})")
    private val WX_ESC_U = Regex("\\\\u([0-9a-fA-F]{4})")
    private val WX_ENT_HEX = Regex("&#x([0-9a-fA-F]{1,6});")
    private val WX_ENT_DEC = Regex("&#([0-9]{1,7});")

    /** 解码 \xNN、\uNNNN、&#xNN;、&#NN;（与 Lp1c 的转义处理一致） */
    private fun wxDecodeEscapes(s: String): String {
        var r = s
        r = WX_ESC_X.replace(r) { it.groupValues[1].toInt(16).toChar().toString() }
        r = WX_ESC_U.replace(r) { it.groupValues[1].toInt(16).toChar().toString() }
        r = WX_ENT_HEX.replace(r) { val c = it.groupValues[1].toInt(16); if (c in 1..0x10FFFF) String(Character.toChars(c)) else it.value }
        r = WX_ENT_DEC.replace(r) { val c = it.groupValues[1].toInt(); if (c in 1..0x10FFFF) String(Character.toChars(c)) else it.value }
        return unescapeHtml(r)
    }

    private fun wxFetch(url: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", WX_UA)
            .header("Referer", "https://mp.weixin.qq.com/")
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9")
            .build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code}")
            return r.body?.string().orEmpty()
        }
    }

    private fun wxPickImage(u: String): String {
        var v = wxDecodeEscapes(u.trim())
        if (v.startsWith("//")) v = "https:" + v
        if (v.startsWith("http://")) v = "https://" + v.substring(7)
        return if (v.startsWith("https://")) v else ""
    }

    fun parseWechat(url: String): Parsed? {
        val html = try { wxFetch(url) } catch (e: Exception) { return null }
        if (html.isEmpty()) return null
        // 安全验证 / 环境异常页：无法直接取文章
        if (WX_VERIFY.any { html.contains(it) }) return null

        // 1) 标题
        var title = ""
        WX_TITLE_RE1.find(html)?.let { title = wxDecodeEscapes(it.groupValues[2].replace(Regex("<[^>]+>"), "")).trim() }
        if (title.isEmpty()) WX_TITLE_RE2.find(html)?.let { title = wxDecodeEscapes(it.groupValues[2].replace(Regex("<[^>]+>"), "")).trim() }
        if (title.isEmpty()) WX_MSG_TITLE.find(html)?.let { title = wxDecodeEscapes(it.groupValues[2]).trim() }
        if (title.isEmpty()) title = metaContent(html, "og:title")
        if (title.isEmpty()) WX_TITLE_RE3.find(html)?.let { title = wxDecodeEscapes(it.groupValues[1].replace(Regex("<[^>]+>"), "")).trim() }

        // 2) 作者
        var author = ""
        WX_NICK.find(html)?.let { author = wxDecodeEscapes(it.groupValues[2]).trim() }
        if (author.isEmpty()) WX_TITLE_RE2.find(html)?.let { author = wxDecodeEscapes(it.groupValues[2].replace(Regex("<[^>]+>"), "")).trim() }

        // 3) 封面
        var cover = ""
        WX_COVER1.find(html)?.let { cover = wxPickImage(it.groupValues[2]) }
        if (cover.isEmpty()) WX_COVER2.find(html)?.let { cover = wxPickImage(it.groupValues[2]) }
        if (cover.isEmpty()) WX_COVER3.find(html)?.let { cover = wxPickImage(it.groupValues[2]) }
        if (cover.isEmpty()) cover = metaContent(html, "og:image")

        // 4) 正文区域（js_content 起，截到页面底部区域/第一个 <script> 前）
        var body = html
        val ci = Regex("\\bid\\s*=\\s*['\"]js_content['\"]").find(html)?.range?.first ?: -1
        if (ci >= 0) {
            body = html.substring(ci)
            var cut = body.length
            for (t in WX_TAIL) {
                val i = body.indexOf(t, 20)
                if (i > 0 && i < cut) cut = i
            }
            body = body.substring(0, cut)
        }

        val imgs = ArrayList<String>()
        fun add(u: String) {
            val v = wxPickImage(u)
            if (v.isNotEmpty() && !imgs.contains(v)) imgs.add(v)
        }

        // 5) <img> 的 data-src（懒加载真图）优先，其次 src
        WX_IMG_TAG.findAll(body).forEach { m ->
            val tag = m.value
            val ds = WX_ATTR_SRC.find(tag) ?: WX_ATTR_SRC2.find(tag)
            if (ds != null) {
                val v = ds.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: ""
                if (v.startsWith("data:")) return@forEach
                add(v)
            }
        }
        // 6) background-image: url(...)
        WX_BG_URL.findAll(body).forEach { m -> add(m.groupValues[1]) }
        // 7) 图片消息（picture_page_info_list → cdn_url）
        if (WX_PIC_PAGE.containsMatchIn(html)) {
            WX_CDN_URL.findAll(html).forEach { m -> add(m.groupValues[2]) }
        }
        // 8) 兜底：整页 mmbiz 图（仅保留正文区内的）
        if (imgs.isEmpty()) {
            Regex("data-src\\s*=\\s*[\"'](https?://mmbiz\\.qpic\\.cn/[^\"']+)[\"']").findAll(body).forEach {
                add(it.groupValues[1])
            }
        }
        if (imgs.isEmpty()) return null
        return Parsed(title.ifEmpty { "公众号文章" }, author, cover.ifEmpty { imgs.first() }, imgs, "")
    }

}
