package com.hiweny.snowline.net

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.WebResourceResponse
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 收藏图片的本地缓存（存于 app 内部存储 filesDir/colcache）：
 *  - 收藏/导入后，后台把直链对应原图下载到本地
 *  - WebView 请求同一 URL 时由 shouldInterceptRequest 直接读本地文件（命中即秒开）
 *  - 也可把图存到手机相册（解析结果卡片上的 ↓ 按钮）
 */
object MediaCache {

    private var ctx: Context? = null
    private var dir: File? = null
    private val map = ConcurrentHashMap<String, String>()   // url -> filename
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val bad = ConcurrentHashMap<String, Long>()      // 失败过的 url -> 时间
    private val pool = Executors.newFixedThreadPool(2)

    private val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .retryOnConnectionFailure(true).build()

    @Synchronized
    fun init(c: Context) {
        if (ctx != null) return
        ctx = c.applicationContext
        val d = File(c.applicationContext.filesDir, "colcache")
        d.mkdirs()
        dir = d
        try {
            val f = File(d, "index.txt")
            if (f.exists()) {
                f.forEachLine { line ->
                    val i = line.indexOf('\t')
                    if (i > 0) {
                        val name = line.substring(0, i)
                        val url = line.substring(i + 1)
                        if (File(d, name).exists()) map[url] = name
                    }
                }
            }
        } catch (e: Exception) { /* ignore */ }
    }

    private fun sha1(s: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        return md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun saveIndex() {
        val d = dir ?: return
        try {
            val sb = StringBuilder()
            for ((u, n) in map) sb.append(n).append('\t').append(u).append('\n')
            val tmp = File(d, "index.tmp")
            tmp.writeText(sb.toString())
            tmp.renameTo(File(d, "index.txt"))
        } catch (e: Exception) { /* ignore */ }
    }

    fun localFile(url: String): File? {
        val d = dir ?: return null
        val n = map[url] ?: return null
        val f = File(d, n)
        return if (f.exists() && f.length() > 0) f else null
    }

    private fun mimeOf(name: String): String = when {
        name.endsWith(".png", true) -> "image/png"
        name.endsWith(".webp", true) -> "image/webp"
        name.endsWith(".gif", true) -> "image/gif"
        name.endsWith(".mp4", true) -> "video/mp4"
        else -> "image/jpeg"
    }

    /** 把 corsproxy 之类的包装 URL 还原成原始图片 URL */
    private fun unwrap(url: String): String {
        if (url.contains("corsproxy.io") || url.contains("corsfix.com") || url.contains("cors.lol") || url.contains("cors.isteed.cc") || url.contains("cors.eu.org")) {
            val i = url.indexOf("url=")
            if (i >= 0) {
                try { return URLDecoder.decode(url.substring(i + 4), "UTF-8") } catch (e: Exception) {}
            }
        }
        return url
    }

    /** shouldInterceptRequest 用：命中本地缓存就返回本地文件 */
    fun serve(url: String): WebResourceResponse? {
        if (ctx == null) return null
        val u = unwrap(url)
        val f = localFile(u) ?: localFile(url) ?: return null
        return try {
            val resp = WebResourceResponse(mimeOf(f.name), "utf-8", FileInputStream(f))
            resp.responseHeaders = mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Cache-Control" to "public, max-age=86400"
            )
            resp
        } catch (e: Exception) { null }
    }

    /** 把一组 URL 加入后台下载队列 */
    fun enqueue(urls: List<String>) {
        if (ctx == null) return
        val now = System.currentTimeMillis()
        for (raw in urls) {
            val u = unwrap(raw).trim()
            if (!u.startsWith("http")) continue
            if (map.containsKey(u)) continue
            if (pending.contains(u)) continue
            val b = bad[u]
            if (b != null && now - b < 10 * 60 * 1000) continue
            pending.add(u)
            pool.execute {
                try {
                    if (download(u)) bad.remove(u) else bad[u] = System.currentTimeMillis()
                } catch (e: Exception) {
                    bad[u] = System.currentTimeMillis()
                } finally {
                    pending.remove(u)
                }
            }
        }
    }

    private fun download(url: String): Boolean {
        val d = dir ?: return false
        val req = Request.Builder().url(url).header("User-Agent", UA)
            .header("Accept", "image/*,*/*;q=0.8").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return false
            val bytes = r.body?.bytes() ?: return false
            if (bytes.isEmpty()) return false
            val ct = r.header("Content-Type") ?: ""
            var ext = ".jpg"
            val path = url.substringBefore('?')
            val dot = path.lastIndexOf('.')
            if (dot > 0) {
                val e = path.substring(dot + 1).lowercase()
                if (e in listOf("jpg", "jpeg", "png", "webp", "gif")) ext = "." + e
            }
            if (ct.contains("png")) ext = ".png" else if (ct.contains("webp")) ext = ".webp" else if (ct.contains("gif")) ext = ".gif"
            val name = sha1(url) + ext
            val f = File(d, name)
            f.writeBytes(bytes)
            map[url] = name
            saveIndex()
            return true
        }
    }

    // ---------------- 保存到手机相册 ----------------

    private fun fetchBytes(url: String): ByteArray? {
        val local = localFile(url)
        if (local != null) return try { local.readBytes() } catch (e: Exception) { null }
        val req = Request.Builder().url(url).header("User-Agent", UA)
            .header("Accept", "image/*,*/*;q=0.8").build()
        return try {
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.bytes()
            }
        } catch (e: Exception) { null }
    }

    /** 把字节写入本地缓存（导入图片本体时用） */
    fun storeBytes(url: String, bytes: ByteArray, extHint: String = ""): Boolean {
        val d = dir ?: return false
        val ext = if (extHint.isNotEmpty()) "." + extHint.trimStart('.') else extOf(url)
        return try {
            val name = sha1(url) + ext
            File(d, name).writeBytes(bytes)
            map[url] = name
            saveIndex()
            true
        } catch (e: Exception) { false }
    }

    /** 从 URL 推断扩展名（.jpg/.png/.webp/.gif） */
    fun extOf(url: String): String {
        val path = url.substringBefore('?')
        val dot = path.lastIndexOf('.')
        if (dot > 0) {
            val e = path.substring(dot + 1).lowercase()
            if (e in listOf("jpg", "jpeg", "png", "webp", "gif")) return "." + e
        }
        return ".jpg"
    }

    /** 取图片字节：优先本地缓存，否则直接下载 */
    fun bytesFor(url: String): ByteArray? = fetchBytes(url)

    /** 下载一张图并写入系统相册（Pictures/Snowline） */
    fun saveToGallery(url: String): Boolean {
        val c = ctx ?: return false
        val bytes = fetchBytes(url) ?: return false
        return try {
            saveBytesToGallery(bytes, url)
        } catch (e: Exception) { false }
    }

    private fun saveBytesToGallery(bytes: ByteArray, url: String): Boolean {
        val c = ctx ?: return false
        var ext = "jpg"; var mime = "image/jpeg"
        val path = url.substringBefore('?')
        val dot = path.lastIndexOf('.')
        if (dot > 0) {
            val e = path.substring(dot + 1).lowercase()
            if (e in listOf("jpg", "jpeg", "png", "webp", "gif")) { ext = e; mime = if (e == "jpg") "image/jpeg" else "image/$e" }
        }
        val name = "snowline_" + System.currentTimeMillis() + "." + ext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues()
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, name)
            cv.put(MediaStore.Images.Media.MIME_TYPE, mime)
            cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Snowline")
            val uri: Uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: return false
            c.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
            return true
        } else {
            // Android 9 及以下：没有存储权限时写公共目录会失败，回退到应用专属图片目录
            try {
                @Suppress("DEPRECATION")
                val dirP = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Snowline")
                if (!dirP.exists()) dirP.mkdirs()
                val f = File(dirP, name)
                f.writeBytes(bytes)
                if (f.exists() && f.length() > 0) return true
            } catch (e: Exception) { /* fallthrough */ }
            return try {
                val dirA = File(c.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Snowline")
                if (!dirA.exists()) dirA.mkdirs()
                val f = File(dirA, name)
                f.writeBytes(bytes)
                true
            } catch (e: Exception) { false }
        }
    }
}
