package com.anon.sky.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.anon.sky.core.AgentSafetyPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

data class WorkspaceEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long
)

fun mimeTypeFor(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "application/javascript"
        "json" -> "application/json"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "xml" -> "application/xml"
        "txt", "md", "kt", "kts", "java", "py", "cpp", "c", "h", "hpp", "ts", "tsx", "jsx",
        "sh", "rs", "go", "cs", "php", "sql", "gradle", "yaml", "yml", "toml" -> "text/plain"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}

/**
 * File engine over a user-granted Storage Access Framework folder.
 * Every path is relative to the selected tree; traversal outside it is rejected.
 */
class WorkspaceStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("anon_sky_workspace", Context.MODE_PRIVATE)
    private val backupPrefs = appContext.getSharedPreferences("anon_sky_workspace_backups", Context.MODE_PRIVATE)

    fun connect(uri: Uri): Result<String> = runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        appContext.contentResolver.takePersistableUriPermission(uri, flags)
        val tree = DocumentFile.fromTreeUri(appContext, uri) ?: throw IllegalStateException("Klasör açılamadı.")
        if (!tree.exists()) throw IllegalStateException("Seçilen klasör bulunamadı.")
        if (!tree.canWrite()) throw IllegalStateException("Seçilen klasör yazmaya kapalı. Başka bir klasör seç.")
        prefs.edit().putString(KEY_TREE_URI, uri.toString()).apply()
        "Çalışma klasörü bağlandı: ${folderLabel()}"
    }

    fun disconnect() {
        prefs.edit().remove(KEY_TREE_URI).apply()
    }

    fun treeUri(): Uri? = prefs.getString(KEY_TREE_URI, null)?.let(Uri::parse)

    fun isConnected(): Boolean = treeUri() != null

    fun folderLabel(): String {
        val uri = treeUri() ?: return "Seçilmedi"
        val segment = uri.lastPathSegment.orEmpty()
        val path = segment.substringAfter(':', segment)
        val label = path.substringAfterLast('/').trim('/')
        return label.ifBlank { "Çalışma klasörü" }
    }

    fun list(dir: String = ""): Result<List<WorkspaceEntry>> = runCatching {
        val cleanDir = if (dir.isBlank()) "" else requirePath(dir)
        val target = resolveDir(cleanDir.split('/').filter { it.isNotBlank() }, create = false)
            ?: throw IllegalStateException("Klasör bulunamadı: ${cleanDir.ifBlank { "/" }}")
        if (!target.isDirectory) throw IllegalStateException("Bu yol bir klasör değil: $cleanDir")
        target.listFiles().map { doc ->
            val name = doc.name ?: "(isimsiz)"
            WorkspaceEntry(
                name = name,
                path = if (cleanDir.isBlank()) name else "$cleanDir/$name",
                isDirectory = doc.isDirectory,
                size = doc.length()
            )
        }.sortedWith(compareByDescending<WorkspaceEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            .take(200)
    }

    fun readText(path: String, maxChars: Int = 80_000): Result<String> = runCatching {
        val clean = requirePath(path)
        val doc = findDoc(clean) ?: throw IllegalStateException("Dosya bulunamadı: $clean")
        if (doc.isDirectory) throw IllegalStateException("Bu bir klasör, dosya değil: $clean")
        appContext.contentResolver.openInputStream(doc.uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                val out = StringBuilder()
                while (out.length < maxChars) {
                    val count = reader.read(buffer, 0, minOf(buffer.size, maxChars - out.length))
                    if (count < 0) break
                    out.append(buffer, 0, count)
                }
                out.toString().replace("\u0000", "")
            }
        } ?: throw IllegalStateException("Dosya açılamadı: $clean")
    }

    fun readBytes(path: String, maxBytes: Int = 2_000_000): Result<ByteArray> = runCatching {
        val clean = requirePath(path)
        val doc = findDoc(clean) ?: throw IllegalStateException("Dosya bulunamadı: $clean")
        if (doc.isDirectory) throw IllegalStateException("Bu bir klasör: $clean")
        appContext.contentResolver.openInputStream(doc.uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maxBytes) throw IllegalStateException("Dosya izin verilen boyuttan büyük.")
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        } ?: throw IllegalStateException("Dosya açılamadı: $clean")
    }

    fun writeText(path: String, text: String): Result<String> =
        writeBytes(path, text.toByteArray(Charsets.UTF_8))

    fun writeBytes(path: String, bytes: ByteArray): Result<String> = runCatching {
        val clean = requirePath(path)
        val segments = clean.split('/')
        val parent = resolveDir(segments.dropLast(1), create = true)
            ?: throw IllegalStateException("Hedef klasör oluşturulamadı.")
        val name = segments.last()
        var doc = findChild(parent, name)
        if (doc != null && doc.isDirectory) throw IllegalStateException("Aynı adla bir klasör var: $name")
        if (doc == null) {
            doc = parent.createFile(mimeTypeFor(name), name)
                ?: throw IllegalStateException("Dosya oluşturulamadı: $name")
        } else if (doc.length() in 0..MAX_BACKUP_BYTES) {
            // Keep the previous version so the user (or the agent) can undo an overwrite.
            runCatching { readDocumentBytes(doc) }.getOrNull()?.let { saveBackup(clean, it) }
        }
        if (!writeStream(doc, bytes)) throw IllegalStateException("Dosya yazılamadı: $name")
        "Dosya kaydedildi: $clean (${bytes.size} bayt)"
    }

    fun createFolder(path: String): Result<String> = runCatching {
        val clean = requirePath(path)
        val segments = clean.split('/')
        val parent = resolveDir(segments.dropLast(1), create = true)
            ?: throw IllegalStateException("Üst klasör oluşturulamadı.")
        val existing = findChild(parent, segments.last())
        if (existing != null) {
            if (existing.isDirectory) return@runCatching "Klasör zaten var: $clean"
            throw IllegalStateException("Aynı adla bir dosya var: ${segments.last()}")
        }
        parent.createDirectory(segments.last()) ?: throw IllegalStateException("Klasör oluşturulamadı: $clean")
        "Klasör oluşturuldu: $clean"
    }

    fun rename(path: String, newName: String): Result<String> = runCatching {
        val clean = requirePath(path)
        val fresh = AgentSafetyPolicy.sanitizeFileName(newName)
            ?: throw IllegalArgumentException("Yeni ad geçersiz: $newName")
        val doc = findDoc(clean) ?: throw IllegalStateException("Öğe bulunamadı: $clean")
        val parentPath = clean.substringBeforeLast('/', "")
        val parent = resolveDir(parentPath.split('/').filter { it.isNotBlank() }, create = false)
            ?: throw IllegalStateException("Üst klasör bulunamadı.")
        if (findChild(parent, fresh) != null) throw IllegalStateException("Bu ad zaten kullanılıyor: $fresh")
        if (!doc.renameTo(fresh)) throw IllegalStateException("Yeniden adlandırılamadı: $clean")
        val newPath = if (parentPath.isBlank()) fresh else "$parentPath/$fresh"
        "Yeniden adlandırıldı: $clean → $newPath"
    }

    fun delete(path: String): Result<String> = runCatching {
        val clean = requirePath(path)
        val doc = findDoc(clean) ?: throw IllegalStateException("Silinecek öğe bulunamadı: $clean")
        if (!doc.delete()) throw IllegalStateException("Silinemedi: $clean")
        "Silindi: $clean"
    }

    fun copy(src: String, dest: String): Result<String> = runCatching {
        val cleanSrc = requirePath(src)
        val cleanDest = requirePath(dest)
        if (cleanSrc.equals(cleanDest, ignoreCase = true)) throw IllegalArgumentException("Kaynak ve hedef aynı.")
        val source = findDoc(cleanSrc) ?: throw IllegalStateException("Kaynak bulunamadı: $cleanSrc")
        if (source.isDirectory) throw IllegalStateException("Klasör kopyalama desteklenmiyor; dosya kopyala.")
        val bytes = readBytes(cleanSrc).getOrThrow()
        writeBytes(cleanDest, bytes).getOrThrow()
        "Kopyalandı: $cleanSrc → $cleanDest"
    }

    fun move(src: String, dest: String): Result<String> = runCatching {
        val cleanSrc = requirePath(src)
        val cleanDest = requirePath(dest)
        if (cleanSrc.equals(cleanDest, ignoreCase = true)) throw IllegalArgumentException("Kaynak ve hedef aynı.")
        val source = findDoc(cleanSrc) ?: throw IllegalStateException("Kaynak bulunamadı: $cleanSrc")
        if (source.isDirectory) throw IllegalStateException("Klasör taşıma desteklenmiyor; dosya taşı.")
        val destinationIsFolder = findDoc(cleanDest)?.isDirectory == true
        val targetPath = if (destinationIsFolder) "$cleanDest/${cleanSrc.substringAfterLast('/')}" else cleanDest
        if (targetPath.equals(cleanSrc, ignoreCase = true)) throw IllegalArgumentException("Kaynak ve hedef aynı.")
        val bytes = readBytes(cleanSrc).getOrThrow()
        writeBytes(targetPath, bytes).getOrThrow()
        if (!source.delete()) return@runCatching "Kopyalandı ama kaynak silinemedi: $cleanSrc → $targetPath"
        "Taşındı: $cleanSrc → $targetPath"
    }

    fun extractZip(zipPath: String, destDir: String): Result<String> = runCatching {
        val cleanZip = requirePath(zipPath)
        val cleanDest = if (destDir.isBlank()) "" else requirePath(destDir)
        val bytes = readBytes(cleanZip, maxBytes = 30_000_000).getOrThrow()
        var count = 0
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val rawName = entry.name.replace('\\', '/').trimStart('/')
                if (entry.isDirectory || rawName.endsWith("/")) {
                    zip.closeEntry()
                    continue
                }
                val safeEntry = AgentSafetyPolicy.sanitizeWorkspacePath(rawName)
                if (safeEntry == null) {
                    zip.closeEntry()
                    continue
                }
                val fullPath = if (cleanDest.isBlank()) safeEntry else "$cleanDest/$safeEntry"
                val data = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val countBytes = zip.read(buffer)
                    if (countBytes < 0) break
                    data.write(buffer, 0, countBytes)
                    if (data.size() > 20_000_000) throw IllegalStateException("ZIP içindeki dosya çok büyük: $safeEntry")
                }
                writeBytes(fullPath, data.toByteArray()).getOrThrow()
                count++
                zip.closeEntry()
            }
        }
        if (count == 0) throw IllegalStateException("ZIP içinde çıkarılabilir dosya bulunamadı.")
        "ZIP çıkarıldı: $count dosya → ${cleanDest.ifBlank { "/" }}"
    }

    fun exists(path: String): Boolean {
        val clean = AgentSafetyPolicy.sanitizeWorkspacePath(path) ?: return false
        return runCatching { findDoc(clean) != null }.getOrDefault(false)
    }

    private fun requirePath(path: String): String =
        AgentSafetyPolicy.sanitizeWorkspacePath(path)
            ?: throw IllegalArgumentException("Dosya yolu geçersiz: ${path.take(80)}")

    private fun root(): DocumentFile? {
        val uri = treeUri() ?: return null
        val doc = DocumentFile.fromTreeUri(appContext, uri) ?: return null
        return doc.takeIf { it.exists() && it.canWrite() }
    }

    private fun requireRoot(): DocumentFile =
        root() ?: throw IllegalStateException("Çalışma klasörü bağlı değil veya yazma izni yok. Çalışma Alanı sekmesinden bir klasör seç.")

    private fun resolveDir(segments: List<String>, create: Boolean): DocumentFile? {
        var current = root() ?: return null
        for (segment in segments) {
            val existing = findChild(current, segment)
            current = when {
                existing?.isDirectory == true -> existing
                existing != null -> return null
                create -> current.createDirectory(segment) ?: return null
                else -> return null
            }
        }
        return current
    }

    private fun findDoc(cleanPath: String): DocumentFile? {
        requireRoot()
        val segments = cleanPath.split('/')
        val parent = resolveDir(segments.dropLast(1), create = false) ?: return null
        return findChild(parent, segments.last())
    }

    private fun findChild(dir: DocumentFile, name: String): DocumentFile? =
        dir.findFile(name) ?: dir.listFiles().firstOrNull { it.name?.equals(name, ignoreCase = true) == true }

    /** Restores the most recent backup of [path] (the overwritten version). */
    fun restore(path: String): Result<String> = runCatching {
        val clean = requirePath(path)
        val array = runCatching { JSONArray(backupPrefs.getString(KEY_BACKUPS, "[]")) }.getOrDefault(JSONArray())
        var backupFile: String? = null
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("path") == clean) backupFile = item.optString("file")
        }
        if (backupFile.isNullOrBlank()) throw IllegalStateException("Bu dosya için yedek bulunamadı: $clean")
        val file = File(File(appContext.filesDir, BACKUP_DIR), backupFile)
        if (!file.exists()) throw IllegalStateException("Yedek dosyası bulunamadı: $clean")
        writeBytes(clean, file.readBytes()).getOrThrow()
        "Önceki sürüm geri yüklendi: $clean (${file.length()} bayt yedekten)"
    }

    private fun readDocumentBytes(doc: DocumentFile): ByteArray =
        appContext.contentResolver.openInputStream(doc.uri)?.use { it.readBytes() } ?: ByteArray(0)

    private fun saveBackup(path: String, bytes: ByteArray) {
        val dir = File(appContext.filesDir, BACKUP_DIR).apply { mkdirs() }
        val fileName = path.replace('/', '_').take(70) + "_" + System.currentTimeMillis() + ".bak"
        File(dir, fileName).writeBytes(bytes)
        val array = runCatching { JSONArray(backupPrefs.getString(KEY_BACKUPS, "[]")) }.getOrDefault(JSONArray())
        val items = buildList {
            for (index in 0 until array.length()) array.optJSONObject(index)?.let { add(it) }
            add(JSONObject().put("path", path).put("file", fileName).put("time", System.currentTimeMillis()))
        }.takeLast(MAX_BACKUPS)
        backupPrefs.edit().putString(KEY_BACKUPS, JSONArray(items).toString()).apply()
        val keep = items.map { it.optString("file") }.toSet()
        dir.listFiles()?.forEach { file -> if (file.name !in keep) runCatching { file.delete() } }
    }

    private fun writeStream(doc: DocumentFile, bytes: ByteArray): Boolean {
        for (mode in listOf("wt", "w")) {
            try {
                val stream = appContext.contentResolver.openOutputStream(doc.uri, mode) ?: continue
                stream.use {
                    it.write(bytes)
                    it.flush()
                }
                return true
            } catch (_: Exception) {
                // try the next mode
            }
        }
        return false
    }

    private companion object {
        const val KEY_TREE_URI = "tree_uri"
        const val KEY_BACKUPS = "backups"
        const val BACKUP_DIR = "workspace_backups"
        const val MAX_BACKUPS = 25
        const val MAX_BACKUP_BYTES = 2_000_000L
    }
}
