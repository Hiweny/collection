package com.hiweny.snowline.net

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 图片本体导入/导出：
 *  - 导出：snowline-bundle.zip = manifest.json（收藏数据，含每条图片直链 + files 映射）+ images/xxx（原图）
 *  - 导入：读 zip，原图写入本地缓存（key=直链），manifest 返回给网页合并进收藏
 */
object BundleZip {

    private const val MANIFEST = "manifest.json"

    private fun isoNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date())

    private fun collectUrls(items: JsonArray): List<String> {
        val out = LinkedHashSet<String>()
        for (el in items) {
            if (!el.isJsonObject) continue
            val o = el.asJsonObject
            val arrEl = o.get("mediaUrls")
            val arr = if (arrEl != null && arrEl.isJsonArray) arrEl.asJsonArray else null
            if (arr != null) for (u in arr) {
                if (u.isJsonPrimitive) {
                    val s = u.asString
                    if (s.startsWith("http")) out.add(s)
                }
            }
            val c = o.get("coverUrl")
            if (c != null && c.isJsonPrimitive && c.asString.startsWith("http")) out.add(c.asString)
        }
        return out.toList()
    }

    /** 导出图片本体 zip；payloadJson 形如 {"items":[...]} */
    fun export(ctx: Context, payloadJson: String, progress: (String) -> Unit): File {
        val root = JsonParser.parseString(payloadJson).asJsonObject
        val items = root.getAsJsonArray("items") ?: JsonArray()
        val urls = collectUrls(items)
        val tmp = File(ctx.cacheDir, "bundle-out")
        if (tmp.exists()) tmp.deleteRecursively()
        tmp.mkdirs()

        val files = JsonObject()
        val local = ArrayList<Pair<String, File>>()
        var idx = 0
        for (u in urls) {
            idx++
            progress("正在下载原图 $idx/${urls.size}")
            val bytes = try { MediaCache.bytesFor(u) } catch (e: Exception) { null } ?: continue
            val ext = MediaCache.extOf(u)
            val entry = "images/" + "%04d".format(idx) + ext
            val f = File(tmp, "%04d".format(idx) + ext)
            try { f.writeBytes(bytes) } catch (e: Exception) { continue }
            files.addProperty(u, entry)
            local.add(Pair(entry, f))
        }

        val manifest = JsonObject()
        manifest.addProperty("type", "snowline-bundle")
        manifest.addProperty("version", 1)
        manifest.addProperty("exportedAt", isoNow())
        manifest.add("items", items)
        manifest.add("files", files)

        val out = File(ctx.filesDir, "snowline-bundle.zip")
        progress("正在打包…")
        ZipOutputStream(out.outputStream().buffered()).use { zos ->
            zos.putNextEntry(ZipEntry(MANIFEST))
            zos.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            for ((name, f) in local) {
                zos.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        tmp.deleteRecursively()
        return out
    }

    /** 导入图片本体 zip：原图写入本地缓存，返回 manifest 文本（找不到 manifest 返回 null） */
    fun import(ctx: Context, ins: InputStream, progress: (String) -> Unit): String? {
        val tmp = File(ctx.cacheDir, "bundle-in")
        if (tmp.exists()) tmp.deleteRecursively()
        tmp.mkdirs()
        var manifest: String? = null
        val names = ArrayList<String>()
        try {
            ZipInputStream(ins.buffered()).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    if (e.isDirectory) continue
                    val n = e.name
                    if (n == MANIFEST || n.endsWith("/$MANIFEST")) {
                        manifest = zis.readBytes().toString(Charsets.UTF_8)
                    } else if (n.startsWith("images/") || n.contains("/images/")) {
                        val base = n.substringAfterLast('/')
                        val f = File(tmp, base)
                        f.outputStream().use { zis.copyTo(it) }
                        names.add(base)
                    }
                }
            }
        } catch (e: Exception) { /* 继续尝试用已读到的内容 */ }

        if (manifest.isNullOrBlank()) { tmp.deleteRecursively(); return null }
        try {
            val root = JsonParser.parseString(manifest).asJsonObject
            val files = root.getAsJsonObject("files")
            if (files != null) {
                var i = 0
                for ((url, entry) in files.entrySet()) {
                    i++
                    val entryName = try { entry.asString } catch (e: Exception) { "" }
                    val base = entryName.substringAfterLast('/')
                    val f = File(tmp, base)
                    if (f.exists()) {
                        progress("正在还原图片 $i/${files.size()}")
                        val ext = if (base.contains('.')) base.substringAfterLast('.') else MediaCache.extOf(url)
                        MediaCache.storeBytes(url, f.readBytes(), ext)
                    }
                }
            }
        } catch (e: Exception) { /* ignore */ }
        tmp.deleteRecursively()
        return manifest
    }
}
