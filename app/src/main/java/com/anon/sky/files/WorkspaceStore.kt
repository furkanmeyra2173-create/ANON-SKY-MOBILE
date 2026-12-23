package com.anon.sky.files

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.anon.sky.core.AgentSafetyPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

data class WorkspaceEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long
)

/** One persisted Storage Access Framework folder granted by the user. */
data class StorageTree(
    val alias: String,
    val uri: Uri,
    val available: Boolean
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
 * Opens the system "All files access" screen for this app (Android 11+).
 * Falls back to the global list, then to the app details page.
 */
fun openAllFilesAccessSettings(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
    val packageUri = Uri.parse("package:${context.packageName}")
    val candidates = listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
    )
    for (intent in candidates) {
        val started = runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (started) return true
    }
    return false
}

/**
 * Unified file engine.
 *
 * 1. Shared storage ("All files access"): Documents, Download, Pictures, Movies, Music,
 *    DCIM and every other public top-level folder under the shared storage root. Paths
 *    are relative to that root, e.g. "Documents/proje/index.html" or "Download/a.zip".
 * 2. Persisted SAF folders (any number): each folder gets a virtual root alias; its
 *    paths look like "Alias/src/main.kt". Access survives reboots.
 *
 * Protected locations (Android/data, Android/obb, Android/sandbox) are rejected before
 * any file API is touched. Backups of overwritten files are kept for RESTORE_FILE.
 */
class WorkspaceStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("anon_sky_workspace", Context.MODE_PRIVATE)
    private val backupPrefs = appContext.getSharedPreferences("anon_sky_workspace_backups", Context.MODE_PRIVATE)

    init {
        migrateLegacyTree()
    }

    // ------------------------------------------------------------------
    // Storage access state
    // ------------------------------------------------------------------

    /** True when the app can work on the whole shared storage on this Android version. */
    fun hasSharedAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)
        } else {
            ContextCompat.checkSelfPermission(
                appContext, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun sharedRoot(): File? {
        if (!hasSharedAccess()) return null
        val directory = @Suppress("DEPRECATION") Environment.getExternalStorageDirectory() ?: return null
        return directory.takeIf { it.isDirectory }
    }

    fun isConnected(): Boolean = sharedRoot() != null || availableTrees().isNotEmpty()

    /** Human-readable state for the UI and the AI prompt. */
    fun storageSummary(): String = buildString {
        if (sharedRoot() != null) {
            append("AÇIK — ortak depolama kökü kullanılabilir (tüm ortak klasörler: Documents, Download, Pictures, Movies, Music, DCIM, ...).")
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            append("KAPALI — tüm dosyalara erişim izni verilmedi.")
        } else {
            append("KAPALI — depolama izni verilmedi.")
        }
        val available = availableTrees()
        if (available.isNotEmpty()) {
            append(" Ek kalıcı SAF klasörleri: ").append(available.joinToString(", ") { it.alias }).append('.')
        } else {
            append(" Ek kalıcı SAF klasörü yok.")
        }
        val missing = storedTrees().size - available.size
        if (missing > 0) append(" Erişimi kaybolan klasör sayısı: $missing (Bağlantılar ekranından kaldırıp yeniden ekle).")
    }

    /** All persisted SAF folders with their real availability. */
    fun trees(): List<StorageTree> = storedTrees().map { record ->
        StorageTree(record.alias, record.uri, isTreeAvailable(record))
    }

    private fun availableTrees(): List<StorageTree> = trees().filter { it.available }

    /** Usable roots when LIST_FILES is called with an empty path. */
    fun roots(): List<String> {
        val list = mutableListOf<String>()
        if (sharedRoot() != null) {
            list += "Ortak depolama: Documents, Download, Pictures, Movies, Music, DCIM ve diğer paylaşılan klasörler"
        }
        availableTrees().forEach { list += "${it.alias}/ (kalıcı SAF klasörü)" }
        return list
    }

    // ------------------------------------------------------------------
    // Persisted SAF folders
    // ------------------------------------------------------------------

    /** Adds a user-picked folder with persistent access. Existing folders stay attached. */
    fun addTree(uri: Uri): Result<String> = runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        try {
            appContext.contentResolver.takePersistableUriPermission(uri, flags)
        } catch (_: SecurityException) {
            throw IllegalStateException("Bu klasör kalıcı erişim vermiyor. Sistem dosya seçicisinden bir klasör seç.")
        }
        val tree = DocumentFile.fromTreeUri(appContext, uri) ?: throw IllegalStateException("Klasör açılamadı.")
        if (!tree.exists()) throw IllegalStateException("Seçilen klasör bulunamadı.")
        if (!tree.canWrite()) throw IllegalStateException("Seçilen klasör salt okunur. Yazılabilir bir klasör seç.")
        val existing = storedTrees()
        val already = existing.firstOrNull { it.uri.toString() == uri.toString() }
        if (already != null) return@runCatching "Bu klasör zaten ekli: ${already.alias}"
        val record = TreeRecord(deriveAlias(uri, existing.map { it.alias }, tree.name), uri)
        saveTrees(existing + record)
        "Klasör eklendi: ${record.alias} (kalıcı erişim)"
    }

    fun removeTree(alias: String): Result<String> = runCatching {
        val existing = storedTrees()
        val record = existing.firstOrNull { it.alias == alias }
            ?: throw IllegalStateException("Klasör bulunamadı: $alias")
        saveTrees(existing.filterNot { it.alias == alias })
        runCatching {
            appContext.contentResolver.releasePersistableUriPermission(
                record.uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        "Klasör kaldırıldı: $alias"
    }

    /** Removes every persisted SAF folder (shared storage access is not affected). */
    fun disconnect() {
        storedTrees().forEach { record ->
            runCatching {
                appContext.contentResolver.releasePersistableUriPermission(
                    record.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
        }
        prefs.edit().remove(KEY_TREES).apply()
    }

    private data class TreeRecord(val alias: String, val uri: Uri)

    private fun storedTrees(): List<TreeRecord> {
        val raw = prefs.getString(KEY_TREES, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val alias = item.optString("alias").trim()
                    val uri = item.optString("uri").trim()
                    if (alias.isNotEmpty() && uri.startsWith("content://")) add(TreeRecord(alias, Uri.parse(uri)))
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveTrees(records: List<TreeRecord>) {
        val array = JSONArray()
        records.forEach { record ->
            array.put(JSONObject().put("alias", record.alias).put("uri", record.uri.toString()))
        }
        prefs.edit().putString(KEY_TREES, array.toString()).apply()
    }

    private fun isTreeAvailable(record: TreeRecord): Boolean = runCatching {
        val persisted = appContext.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri.toString() == record.uri.toString() && permission.isReadPermission
        }
        if (!persisted) return false
        val doc = DocumentFile.fromTreeUri(appContext, record.uri) ?: return false
        doc.exists()
    }.getOrDefault(false)

    private fun migrateLegacyTree() {
        if (prefs.contains(KEY_TREES)) return
        val legacy = prefs.getString("tree_uri", null)?.takeIf { it.isNotBlank() } ?: return
        val uri = runCatching { Uri.parse(legacy) }.getOrNull() ?: return
        val alias = deriveAlias(uri, emptyList(), null)
        saveTrees(listOf(TreeRecord(alias, uri)))
        prefs.edit().remove("tree_uri").apply()
    }

    private fun deriveAlias(uri: Uri, existingAliases: List<String>, docName: String?): String {
        val segment = uri.lastPathSegment.orEmpty()
        val afterColon = segment.substringAfter(':', segment).trim('/')
        val rawBase = afterColon.substringAfterLast('/').ifBlank { docName.orEmpty() }.ifBlank { "Klasör" }
        val cleaned = rawBase.filter { it.isLetterOrDigit() || it in "._- ()+" }.trim().take(60).trimEnd('.')
        val base = cleaned.ifBlank { "Klasör" }
        val taken = existingAliases.map { it.lowercase() }.toSet()
        if (base.lowercase() !in taken) return base
        var index = 2
        while ("$base ($index)".lowercase() in taken) index++
        return "$base ($index)"
    }

    // ------------------------------------------------------------------
    // Path handling
    // ------------------------------------------------------------------

    /**
     * Normalizes user/model paths: full /storage/emulated/0/... paths and "primary:"
     * prefixes become plain relative paths. Returns "" for the shared root, or null for
     * invalid/traversal input.
     */
    fun normalizePath(raw: String): String? = normalizeInput(raw)

    private fun normalizeInput(raw: String): String? {
        var path = raw.trim().replace('\\', '/')
        if (path.isEmpty() || path == "/" || path == ".") return ""
        val rootPath = runCatching { sharedRoot()?.absolutePath }.getOrNull()?.trimEnd('/')
        val prefixes = listOfNotNull(rootPath, "/storage/emulated/0", "/sdcard")
        for (prefix in prefixes) {
            if (path == prefix) return ""
            if (path.startsWith("$prefix/")) {
                path = path.substring(prefix.length + 1)
                break
            }
        }
        path = path.removePrefix("primary:").trim('/')
        if (path.isEmpty()) return ""
        return AgentSafetyPolicy.sanitizeWorkspacePath(path)
    }

    /** Android/data, Android/obb and Android/sandbox hold other apps' private data. */
    private fun rejectProtected(normalized: String) {
        if (normalized.isEmpty()) return
        val segments = normalized.split('/')
        if (segments.size >= 2) {
            val first = segments[0].lowercase()
            val second = segments[1].lowercase()
            if (first == "android" && second in PROTECTED_ANDROID_DIRS) {
                throw SecurityException(
                    "Korumalı uygulama verisine erişim engellendi: ${segments.take(2).joinToString("/")}. " +
                        "Yalnızca ortak klasörler kullanılabilir."
                )
            }
        }
    }

    private data class Resolved(val fs: Fs, val rel: String, val display: String)

    private fun resolve(raw: String, allowRoot: Boolean = false): Resolved {
        val normalized = normalizeInput(raw)
            ?: throw IllegalArgumentException("Dosya yolu geçersiz veya güvenlik nedeniyle engellendi: ${raw.take(80)}")
        rejectProtected(normalized)
        if (normalized.isEmpty()) {
            if (!allowRoot) throw IllegalArgumentException("Kök klasör üzerinde bu işlem yapılamaz.")
            val shared = sharedFs() ?: throw IllegalStateException(noStorageMessage())
            return Resolved(shared, "", "/")
        }
        val segments = normalized.split('/')
        val tree = availableTrees().firstOrNull { it.alias.equals(segments.first(), ignoreCase = true) }
        if (tree != null) {
            val inner = segments.drop(1).joinToString("/")
            return Resolved(SafFs(tree), inner, normalized)
        }
        val shared = sharedFs()
        if (shared != null) return Resolved(shared, normalized, normalized)
        val aliases = availableTrees().map { it.alias }
        val hint = if (aliases.isEmpty()) {
            "Hiç depolama erişimi yok. Tüm dosyalara erişim iznini ver veya Bağlantılar ekranından bir klasör ekle."
        } else {
            "Kullanılabilir klasörler: ${aliases.joinToString(", ")}. " +
                "Tüm ortak klasörler (Documents, Download, Pictures, Movies, Music...) için tüm dosyalara erişim iznini ver."
        }
        throw IllegalStateException("'${segments.first()}' için erişim yok. $hint")
    }

    private fun sharedFs(): Fs? = sharedRoot()?.let { SharedFs(it) }

    private fun noStorageMessage(): String =
        "Depolama erişimi yok. Sistem İzinleri ekranından tüm dosyalara erişim izni ver veya Bağlantılar ekranından bir klasör ekle."

    private fun joinPath(prefix: String, name: String): String = when {
        prefix.isEmpty() || prefix == "/" -> name
        prefix.endsWith("/") -> prefix + name
        else -> "$prefix/$name"
    }

    // ------------------------------------------------------------------
    // Public file operations
    // ------------------------------------------------------------------

    fun list(dir: String = ""): Result<List<WorkspaceEntry>> = runCatching {
        val normalized = normalizeInput(dir)
            ?: throw IllegalArgumentException("Klasör yolu geçersiz: ${dir.take(80)}")
        rejectProtected(normalized)
        if (normalized.isEmpty()) return@runCatching listRoots()
        val resolved = resolve(normalized)
        resolved.fs.list(resolved.rel).map { raw ->
            WorkspaceEntry(
                name = raw.name,
                path = joinPath(normalized, raw.name),
                isDirectory = raw.isDirectory,
                size = raw.size
            )
        }.sortedWith(
            compareByDescending<WorkspaceEntry> { it.isDirectory }.thenBy { it.name.lowercase() }
        ).take(MAX_LIST)
    }

    private fun listRoots(): List<WorkspaceEntry> {
        val entries = mutableListOf<WorkspaceEntry>()
        val seen = mutableSetOf<String>()
        val shared = sharedRoot()
        if (shared != null) {
            val listed = runCatching { SharedFs(shared).list("") }.getOrDefault(emptyList())
            listed.forEach { raw ->
                entries += WorkspaceEntry(raw.name, raw.name, raw.isDirectory, raw.size)
                seen += raw.name.lowercase()
            }
        }
        availableTrees().forEach { tree ->
            if (tree.alias.lowercase() !in seen) {
                entries += WorkspaceEntry(tree.alias, tree.alias, true, 0)
                seen += tree.alias.lowercase()
            }
        }
        if (entries.isEmpty() && !isConnected()) throw IllegalStateException(noStorageMessage())
        return entries.sortedWith(
            compareByDescending<WorkspaceEntry> { it.isDirectory }.thenBy { it.name.lowercase() }
        ).take(MAX_LIST)
    }

    fun readBytes(path: String, maxBytes: Int = 2_000_000): Result<ByteArray> = runCatching {
        val resolved = resolve(path)
        resolved.fs.openInput(resolved.rel).use { input -> readLimited(input, maxBytes) }
    }

    fun readText(path: String, maxChars: Int = 80_000): Result<String> = runCatching {
        val maxBytes = (maxChars.toLong() * 4 + 64).coerceIn(65_536L, MAX_READ_BYTES)
        val bytes = readBytes(path, maxBytes.toInt()).getOrThrow()
        bytes.toString(Charsets.UTF_8).replace("\u0000", "").take(maxChars)
    }

    fun writeText(path: String, text: String): Result<String> =
        writeBytes(path, text.toByteArray(Charsets.UTF_8))

    fun writeBytes(path: String, bytes: ByteArray): Result<String> = runCatching {
        val resolved = resolve(path)
        if (resolved.rel.isEmpty()) throw IllegalArgumentException("Kök klasöre dosya yazılamaz.")
        if (resolved.fs.exists(resolved.rel) && resolved.fs.isDir(resolved.rel)) {
            throw IllegalStateException("Aynı adla bir klasör var: ${resolved.display}")
        }
        backupExisting(resolved)
        resolved.fs.prepareWrite(resolved.rel)
        resolved.fs.openOutput(resolved.rel).use { output ->
            output.write(bytes)
            output.flush()
        }
        "Dosya kaydedildi: ${resolved.display} (${bytes.size} bayt)"
    }

    fun createFolder(path: String): Result<String> = runCatching {
        val resolved = resolve(path)
        if (resolved.rel.isEmpty()) throw IllegalArgumentException("Kök klasör oluşturulamaz.")
        if (resolved.fs.exists(resolved.rel)) {
            if (resolved.fs.isDir(resolved.rel)) return@runCatching "Klasör zaten var: ${resolved.display}"
            throw IllegalStateException("Aynı adla bir dosya var: ${resolved.display}")
        }
        resolved.fs.mkdirs(resolved.rel)
        "Klasör oluşturuldu: ${resolved.display}"
    }

    fun rename(path: String, newName: String): Result<String> = runCatching {
        val resolved = resolve(path)
        if (resolved.rel.isEmpty()) throw IllegalArgumentException("Kök klasör yeniden adlandırılamaz.")
        if (!resolved.fs.exists(resolved.rel)) throw IllegalStateException("Öğe bulunamadı: ${resolved.display}")
        val fresh = AgentSafetyPolicy.sanitizeFileName(newName)
            ?: throw IllegalArgumentException("Yeni ad geçersiz: ${newName.take(60)}")
        val currentName = resolved.rel.substringAfterLast('/')
        if (fresh == currentName) return@runCatching "Ad zaten aynı: ${resolved.display}"
        val parentRel = resolved.rel.substringBeforeLast('/', "")
        val siblingRel = joinPath(parentRel, fresh)
        if (resolved.fs.exists(siblingRel)) throw IllegalStateException("Bu ad zaten kullanılıyor: $fresh")
        val parentDisplay = resolved.display.substringBeforeLast('/', "")
        val newDisplay = joinPath(parentDisplay, fresh)
        resolved.fs.rename(resolved.rel, fresh)
        "Yeniden adlandırıldı: ${resolved.display} → $newDisplay"
    }

    fun delete(path: String): Result<String> = runCatching {
        val resolved = resolve(path)
        if (resolved.rel.isEmpty()) throw IllegalArgumentException("Kök klasör silinemez.")
        if (!resolved.fs.exists(resolved.rel)) throw IllegalStateException("Silinecek öğe bulunamadı: ${resolved.display}")
        resolved.fs.delete(resolved.rel)
        "Silindi: ${resolved.display}"
    }

    fun copy(src: String, dest: String): Result<String> = runCatching {
        val from = resolve(src)
        val to = resolve(dest, allowRoot = true)
        val outcome = copyOrMove(from, to, moving = false)
        "Kopyalandı: ${from.display} → $outcome"
    }

    fun move(src: String, dest: String): Result<String> = runCatching {
        val from = resolve(src)
        val to = resolve(dest, allowRoot = true)
        val outcome = copyOrMove(from, to, moving = true)
        if (outcome.startsWith(COPY_ONLY_PREFIX)) {
            "Hedefe kopyalandı ama kaynak silinemedi: ${from.display} → ${outcome.removePrefix(COPY_ONLY_PREFIX)}"
        } else {
            "Taşındı: ${from.display} → $outcome"
        }
    }

    private fun copyOrMove(from: Resolved, to: Resolved, moving: Boolean): String {
        if (from.rel.isEmpty()) throw IllegalArgumentException("Kök klasör kopyalanamaz veya taşınamaz.")
        if (!from.fs.exists(from.rel)) throw IllegalStateException("Kaynak bulunamadı: ${from.display}")
        val sourceName = from.rel.substringAfterLast('/')
        val destIsFolder = to.fs.exists(to.rel) && to.fs.isDir(to.rel)
        val finalRel = if (destIsFolder) joinPath(to.rel, sourceName) else to.rel
        val finalDisplay = if (destIsFolder) joinPath(to.display, sourceName) else to.display
        if (finalRel.isEmpty()) throw IllegalArgumentException("Hedef yol geçersiz.")
        if (from.fs.id == to.fs.id && finalRel == from.rel) {
            throw IllegalArgumentException("Kaynak ve hedef aynı: ${from.display}")
        }
        if (from.fs.isDir(from.rel) && finalRel.startsWith("${from.rel}/")) {
            throw IllegalArgumentException("Bir klasör kendi içine kopyalanamaz veya taşınamaz.")
        }

        if (moving) {
            // Fast path: moving to a new name in the same folder is a plain rename.
            val fromParent = from.rel.substringBeforeLast('/', "")
            val destParent = finalRel.substringBeforeLast('/', "")
            val destName = finalRel.substringAfterLast('/')
            if (from.fs.id == to.fs.id && fromParent == destParent && !to.fs.exists(finalRel)) {
                val renamed = runCatching {
                    from.fs.rename(from.rel, destName)
                }.getOrDefault(false)
                if (renamed) return finalDisplay
            }
        }

        copyNode(from, to.fs, finalRel, finalDisplay, CopyState())
        if (!moving) return finalDisplay
        val deleted = runCatching { from.fs.delete(from.rel) }.getOrDefault(false)
        return if (deleted) finalDisplay else COPY_ONLY_PREFIX + finalDisplay
    }

    private data class CopyState(var entries: Int = 0, var bytes: Long = 0L)

    private fun copyNode(src: Resolved, dstFs: Fs, dstRel: String, dstDisplay: String, state: CopyState) {
        state.entries += 1
        if (state.entries > MAX_COPY_ENTRIES) {
            throw IllegalStateException("Kopyalama sınırı aşıldı (en fazla $MAX_COPY_ENTRIES öğe).")
        }
        if (src.fs.isDir(src.rel)) {
            if (dstFs.exists(dstRel)) {
                if (!dstFs.isDir(dstRel)) throw IllegalStateException("Hedefte aynı adla dosya var: $dstDisplay")
            } else {
                dstFs.mkdirs(dstRel)
            }
            for (child in src.fs.list(src.rel)) {
                val childSrcRel = joinPath(src.rel, child.name)
                val childSrcDisplay = joinPath(src.display, child.name)
                val childDstRel = joinPath(dstRel, child.name)
                val childDstDisplay = joinPath(dstDisplay, child.name)
                copyNode(Resolved(src.fs, childSrcRel, childSrcDisplay), dstFs, childDstRel, childDstDisplay, state)
            }
            return
        }
        val target = Resolved(dstFs, dstRel, dstDisplay)
        backupExisting(target)
        dstFs.prepareWrite(dstRel)
        src.fs.openInput(src.rel).use { input ->
            dstFs.openOutput(dstRel).use { output ->
                val buffer = ByteArray(65_536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    state.bytes += count
                    if (state.bytes > MAX_COPY_BYTES) {
                        throw IllegalStateException("Kopyalama boyut sınırı aşıldı (en fazla ${MAX_COPY_BYTES / (1024 * 1024)} MB).")
                    }
                    output.write(buffer, 0, count)
                }
                output.flush()
            }
        }
    }

    fun extractZip(zipPath: String, destDir: String): Result<String> = runCatching {
        val cleanZip = normalizeInput(zipPath)
            ?: throw IllegalArgumentException("ZIP yolu geçersiz: ${zipPath.take(80)}")
        val cleanDest = normalizeInput(destDir)
            ?: throw IllegalArgumentException("Hedef klasör yolu geçersiz: ${destDir.take(80)}")
        val bytes = readBytes(cleanZip, maxBytes = MAX_ZIP_BYTES).getOrThrow()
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
                    val read = zip.read(buffer)
                    if (read < 0) break
                    data.write(buffer, 0, read)
                    if (data.size() > MAX_ZIP_ENTRY_BYTES) {
                        throw IllegalStateException("ZIP içindeki dosya çok büyük: $safeEntry")
                    }
                }
                writeBytes(fullPath, data.toByteArray()).getOrThrow()
                count++
                zip.closeEntry()
            }
        }
        if (count == 0) throw IllegalStateException("ZIP içinde çıkarılabilir dosya bulunamadı.")
        "ZIP çıkarıldı: $count dosya → ${cleanDest.ifBlank { "/" }}"
    }

    fun exists(path: String): Boolean = runCatching {
        val resolved = resolve(path)
        resolved.fs.exists(resolved.rel)
    }.getOrDefault(false)

    // ------------------------------------------------------------------
    // Backups (RESTORE_FILE)
    // ------------------------------------------------------------------

    /** Restores the most recent backup of [path] (the version overwritten before the last write). */
    fun restore(path: String): Result<String> = runCatching {
        val resolved = resolve(path)
        if (resolved.rel.isEmpty()) throw IllegalArgumentException("Kök klasör geri yüklenemez.")
        val key = backupKey(resolved)
        val array = runCatching { JSONArray(backupPrefs.getString(KEY_BACKUPS, "[]")) }.getOrDefault(JSONArray())
        var backupFile: String? = null
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            if (item.optString("key") == key) backupFile = item.optString("file")
        }
        if (backupFile.isNullOrBlank()) throw IllegalStateException("Bu dosya için yedek bulunamadı: ${resolved.display}")
        val file = File(File(appContext.filesDir, BACKUP_DIR), backupFile)
        if (!file.exists()) throw IllegalStateException("Yedek dosyası bulunamadı: ${resolved.display}")
        val bytes = file.readBytes()
        backupExisting(resolved)
        resolved.fs.prepareWrite(resolved.rel)
        resolved.fs.openOutput(resolved.rel).use { output ->
            output.write(bytes)
            output.flush()
        }
        "Önceki sürüm geri yüklendi: ${resolved.display} (${bytes.size} bayt yedekten)"
    }

    private fun backupKey(resolved: Resolved): String = "${resolved.fs.id}|${resolved.rel}"

    private fun backupExisting(resolved: Resolved) {
        val existed = runCatching { resolved.fs.exists(resolved.rel) }.getOrDefault(false)
        if (!existed) return
        val size = runCatching { resolved.fs.size(resolved.rel) }.getOrDefault(-1L)
        if (size < 0 || size > MAX_BACKUP_BYTES) return
        val previous = runCatching {
            resolved.fs.openInput(resolved.rel).use { readLimited(it, MAX_BACKUP_BYTES.toInt()) }
        }.getOrNull() ?: return
        saveBackup(backupKey(resolved), resolved.display, previous)
    }

    private fun saveBackup(key: String, display: String, bytes: ByteArray) {
        val dir = File(appContext.filesDir, BACKUP_DIR).apply { mkdirs() }
        val fileName = key.replace('/', '_').replace('|', '_').take(70) + "_" + System.currentTimeMillis() + ".bak"
        File(dir, fileName).writeBytes(bytes)
        val array = runCatching { JSONArray(backupPrefs.getString(KEY_BACKUPS, "[]")) }.getOrDefault(JSONArray())
        val items = buildList {
            for (index in 0 until array.length()) array.optJSONObject(index)?.let { add(it) }
            add(
                JSONObject()
                    .put("key", key)
                    .put("path", display)
                    .put("file", fileName)
                    .put("time", System.currentTimeMillis())
            )
        }.takeLast(MAX_BACKUPS)
        backupPrefs.edit().putString(KEY_BACKUPS, JSONArray(items).toString()).apply()
        val keep = items.map { it.optString("file") }.toSet()
        dir.listFiles()?.forEach { file -> if (file.name !in keep) runCatching { file.delete() } }
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxBytes) throw IllegalStateException("Dosya izin verilen boyuttan büyük (en fazla ${maxBytes / 1024} KB).")
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------------
    // Backends
    // ------------------------------------------------------------------

    private data class RawEntry(val name: String, val isDirectory: Boolean, val size: Long)

    private interface Fs {
        val id: String
        fun exists(rel: String): Boolean
        fun isDir(rel: String): Boolean
        fun size(rel: String): Long
        fun list(rel: String): List<RawEntry>
        fun mkdirs(rel: String): Boolean
        fun prepareWrite(rel: String)
        fun openInput(rel: String): InputStream
        fun openOutput(rel: String): OutputStream
        fun rename(rel: String, newName: String): Boolean
        fun delete(rel: String): Boolean
    }

    /** Direct file access to the shared storage root (requires All files access). */
    private class SharedFs(private val root: File) : Fs {
        override val id: String = "shared"
        private val canonicalRoot: String = root.canonicalPath.trimEnd(File.separatorChar)

        private fun file(rel: String): File {
            val target = if (rel.isBlank()) root else File(root, rel)
            val canonical = target.canonicalPath
            if (canonical != canonicalRoot && !canonical.startsWith(canonicalRoot + File.separator)) {
                throw SecurityException("Depolama kökü dışına çıkan yol engellendi: ${rel.take(80)}")
            }
            return target
        }

        override fun exists(rel: String): Boolean = file(rel).exists()

        override fun isDir(rel: String): Boolean = file(rel).isDirectory

        override fun size(rel: String): Long = file(rel).length()

        override fun list(rel: String): List<RawEntry> {
            val dir = file(rel)
            if (!dir.isDirectory) throw IllegalStateException("Klasör bulunamadı: ${rel.ifBlank { "/" }}")
            return dir.listFiles()?.map { entry ->
                RawEntry(entry.name, entry.isDirectory, if (entry.isDirectory) 0L else entry.length())
            } ?: emptyList()
        }

        override fun mkdirs(rel: String): Boolean {
            val target = file(rel)
            if (target.exists()) {
                if (target.isDirectory) return true
                throw IllegalStateException("Aynı adla bir dosya var: $rel")
            }
            if (!target.mkdirs() && !target.isDirectory) throw IllegalStateException("Klasör oluşturulamadı: $rel")
            return true
        }

        override fun prepareWrite(rel: String) {
            val target = file(rel)
            val parent = target.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
                throw IllegalStateException("Hedef klasör oluşturulamadı: $rel")
            }
            if (target.isDirectory) throw IllegalStateException("Aynı adla bir klasör var: $rel")
            if (!target.exists() && !target.createNewFile() && !target.exists()) {
                throw IllegalStateException("Dosya oluşturulamadı: $rel")
            }
        }

        override fun openInput(rel: String): InputStream {
            val target = file(rel)
            if (target.isDirectory) throw IllegalStateException("Bu bir klasör, dosya değil: $rel")
            if (!target.isFile) throw IllegalStateException("Dosya bulunamadı: $rel")
            return FileInputStream(target)
        }

        override fun openOutput(rel: String): OutputStream {
            val target = file(rel)
            if (target.isDirectory) throw IllegalStateException("Aynı adla bir klasör var: $rel")
            return FileOutputStream(target, false)
        }

        override fun rename(rel: String, newName: String): Boolean {
            val source = file(rel)
            if (!source.exists()) throw IllegalStateException("Öğe bulunamadı: $rel")
            val parent = source.parentFile ?: throw IllegalStateException("Üst klasör bulunamadı: $rel")
            val destination = File(parent, newName)
            if (destination.exists()) throw IllegalStateException("Bu ad zaten kullanılıyor: $newName")
            if (!source.renameTo(destination)) throw IllegalStateException("Yeniden adlandırılamadı: $rel")
            return true
        }

        override fun delete(rel: String): Boolean {
            val target = file(rel)
            if (!target.exists()) throw IllegalStateException("Öğe bulunamadı: $rel")
            val deleted = if (target.isDirectory) target.deleteRecursively() else target.delete()
            if (!deleted) throw IllegalStateException("Silinemedi: $rel")
            return true
        }
    }

    /** Persistent SAF tree access through DocumentFile / ContentResolver. */
    private inner class SafFs(private val tree: StorageTree) : Fs {
        override val id: String = "saf:${tree.alias}"

        private fun rootDoc(): DocumentFile {
            val doc = try {
                DocumentFile.fromTreeUri(appContext, tree.uri)
            } catch (_: Exception) {
                null
            } ?: throw IllegalStateException("Klasör erişimi yok: ${tree.alias}. Bağlantılar ekranından yeniden ekle.")
            if (!doc.exists()) {
                throw IllegalStateException("Klasör erişimi kayboldu: ${tree.alias}. Bağlantılar ekranından yeniden ekle.")
            }
            return doc
        }

        private fun findChild(dir: DocumentFile, name: String): DocumentFile? {
            if (name.isEmpty()) return null
            dir.findFile(name)?.let { return it }
            return dir.listFiles().firstOrNull { it.name?.equals(name, ignoreCase = true) == true }
        }

        private fun resolveDoc(rel: String): DocumentFile? {
            var current = rootDoc()
            if (rel.isEmpty()) return current
            for (segment in rel.split('/')) {
                if (!current.isDirectory) return null
                current = findChild(current, segment) ?: return null
            }
            return current
        }

        private fun resolveDir(rel: String, create: Boolean): DocumentFile {
            var current = rootDoc()
            if (rel.isEmpty()) return current
            for (segment in rel.split('/')) {
                if (!current.isDirectory) throw IllegalStateException("Klasör değil: ${current.name ?: tree.alias}")
                val existing = findChild(current, segment)
                current = when {
                    existing == null && create -> current.createDirectory(segment)
                        ?: throw IllegalStateException("Klasör oluşturulamadı: ${tree.alias}/$rel")
                    existing == null -> throw IllegalStateException("Klasör bulunamadı: ${tree.alias}/$rel")
                    existing.isDirectory -> existing
                    else -> throw IllegalStateException("Aynı adla bir dosya var: $segment")
                }
            }
            return current
        }

        override fun exists(rel: String): Boolean = runCatching { resolveDoc(rel)?.exists() == true }.getOrDefault(false)

        override fun isDir(rel: String): Boolean = runCatching { resolveDoc(rel)?.isDirectory == true }.getOrDefault(false)

        override fun size(rel: String): Long = runCatching { resolveDoc(rel)?.length() ?: 0L }.getOrDefault(0L)

        override fun list(rel: String): List<RawEntry> {
            val dir = resolveDoc(rel) ?: throw IllegalStateException("Klasör bulunamadı: ${tree.alias}${if (rel.isEmpty()) "" else "/$rel"}")
            if (!dir.isDirectory) throw IllegalStateException("Bu yol bir klasör değil: ${tree.alias}/$rel")
            return dir.listFiles().map { child ->
                RawEntry(child.name ?: "(isimsiz)", child.isDirectory, if (child.isDirectory) 0L else child.length())
            }
        }

        override fun mkdirs(rel: String): Boolean {
            val existing = resolveDoc(rel)
            if (existing != null) {
                if (existing.isDirectory) return true
                throw IllegalStateException("Aynı adla bir dosya var: ${tree.alias}/$rel")
            }
            val parentRel = rel.substringBeforeLast('/', "")
            val name = rel.substringAfterLast('/')
            val parent = resolveDir(parentRel, create = true)
            parent.createDirectory(name) ?: throw IllegalStateException("Klasör oluşturulamadı: ${tree.alias}/$rel")
            return true
        }

        override fun prepareWrite(rel: String) {
            val parentRel = rel.substringBeforeLast('/', "")
            val name = rel.substringAfterLast('/')
            if (name.isBlank()) throw IllegalArgumentException("Dosya adı boş.")
            val parent = resolveDir(parentRel, create = true)
            val existing = findChild(parent, name)
            when {
                existing == null -> parent.createFile(mimeTypeFor(name), name)
                    ?: throw IllegalStateException("Dosya oluşturulamadı: ${tree.alias}/$rel")
                existing.isDirectory -> throw IllegalStateException("Aynı adla bir klasör var: ${tree.alias}/$rel")
            }
        }

        override fun openInput(rel: String): InputStream {
            val doc = resolveDoc(rel) ?: throw IllegalStateException("Dosya bulunamadı: ${tree.alias}/$rel")
            if (doc.isDirectory) throw IllegalStateException("Bu bir klasör, dosya değil: ${tree.alias}/$rel")
            return appContext.contentResolver.openInputStream(doc.uri)
                ?: throw IllegalStateException("Dosya açılamadı: ${tree.alias}/$rel")
        }

        override fun openOutput(rel: String): OutputStream {
            val doc = resolveDoc(rel) ?: throw IllegalStateException("Dosya oluşturulamadı: ${tree.alias}/$rel")
            if (doc.isDirectory) throw IllegalStateException("Aynı adla bir klasör var: ${tree.alias}/$rel")
            var lastError: Exception? = null
            for (mode in listOf("wt", "w")) {
                try {
                    val stream = appContext.contentResolver.openOutputStream(doc.uri, mode)
                    if (stream != null) return stream
                } catch (error: Exception) {
                    lastError = error
                }
            }
            throw IllegalStateException(
                "Dosya yazılamadı: ${tree.alias}/$rel" + (lastError?.message?.let { " ($it)" } ?: "")
            )
        }

        override fun rename(rel: String, newName: String): Boolean {
            val parentRel = rel.substringBeforeLast('/', "")
            val name = rel.substringAfterLast('/')
            val parent = resolveDir(parentRel, create = false)
            val doc = findChild(parent, name) ?: throw IllegalStateException("Öğe bulunamadı: ${tree.alias}/$rel")
            if (findChild(parent, newName) != null) throw IllegalStateException("Bu ad zaten kullanılıyor: $newName")
            if (!doc.renameTo(newName)) throw IllegalStateException("Yeniden adlandırılamadı: ${tree.alias}/$rel")
            return true
        }

        override fun delete(rel: String): Boolean {
            val doc = resolveDoc(rel) ?: throw IllegalStateException("Öğe bulunamadı: ${tree.alias}/$rel")
            if (!deleteRecursive(doc)) throw IllegalStateException("Silinemedi: ${tree.alias}/$rel")
            return true
        }

        private fun deleteRecursive(doc: DocumentFile): Boolean {
            if (doc.isDirectory) {
                for (child in doc.listFiles()) {
                    if (!deleteRecursive(child)) return false
                }
            }
            return doc.delete()
        }
    }

    private companion object {
        const val KEY_TREES = "trees"
        const val KEY_BACKUPS = "backups"
        const val BACKUP_DIR = "workspace_backups"
        const val MAX_BACKUPS = 25
        const val MAX_BACKUP_BYTES = 2_000_000L
        const val MAX_LIST = 300
        const val MAX_READ_BYTES = 8_000_000L
        const val MAX_COPY_ENTRIES = 1_000
        const val MAX_COPY_BYTES = 600L * 1024 * 1024
        const val MAX_ZIP_BYTES = 30_000_000
        const val MAX_ZIP_ENTRY_BYTES = 20_000_000
        const val COPY_ONLY_PREFIX = "\u0000"
        val PROTECTED_ANDROID_DIRS = setOf("data", "obb", "sandbox")
    }
}
