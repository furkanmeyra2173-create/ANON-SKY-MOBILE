package com.anon.sky.device

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import com.anon.sky.core.ActionResult
import com.anon.sky.core.AgentSafetyPolicy
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlin.math.min

/** Internal clipboard mirror so paste works even when Android restricts background clipboard reads. */
object SkyClipboard {
    @Volatile var lastText: String = ""
}

/** Real device interaction through the AccessibilityService: gestures, text, clipboard, apps, URLs. */
class UiActions(private val service: SkyAccessibilityService) {

    suspend fun tap(label: String, confirmed: Boolean = false): ActionResult {
        val query = label.trim()
        if (query.isBlank()) return ActionResult(false, "Dokunma hedefi boş. İşlem yapılmadı.")
        if (!confirmed && AgentSafetyPolicy.isBlockedTap(query)) {
            return ActionResult(
                ok = false,
                message = "Bu hedef hassas veya geri alınamaz bir işlem olabilir. Güvenlik nedeniyle dokunulmadı.",
                fatal = true
            )
        }
        val target = findTarget(query) ?: return ActionResult(false, "'$query' adlı görünür hedef bulunamadı.")
        service.flashTarget(target.bounds, query)
        val tapped = gestureTap(target.bounds.centerX().toFloat(), target.bounds.centerY().toFloat(), 60L)
        if (tapped) return ActionResult(true, "'$query' hedefine dokunma komutu gönderildi.", uiChanged = true)
        val clicked = target.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return if (clicked) ActionResult(true, "'$query' hedefine dokunuldu.", uiChanged = true)
        else ActionResult(false, "'$query' hedefi tıklanamadı.")
    }

    suspend fun doubleTap(label: String, confirmed: Boolean = false): ActionResult {
        val query = label.trim()
        if (query.isBlank()) return ActionResult(false, "Dokunma hedefi boş.")
        if (!confirmed && AgentSafetyPolicy.isBlockedTap(query)) {
            return ActionResult(false, "Bu hedef güvenlik nedeniyle engellendi.", fatal = true)
        }
        val target = findTarget(query) ?: return ActionResult(false, "'$query' adlı görünür hedef bulunamadı.")
        service.flashTarget(target.bounds, query)
        val x = target.bounds.centerX().toFloat()
        val y = target.bounds.centerY().toFloat()
        val first = gestureTap(x, y, 50L)
        if (!first) return ActionResult(false, "'$query' hedefi tıklanamadı.")
        gestureTap(x, y, 50L)
        return ActionResult(true, "'$query' hedefine çift dokunma gönderildi.", uiChanged = true)
    }

    suspend fun longPress(label: String, confirmed: Boolean = false): ActionResult {
        val query = label.trim()
        if (query.isBlank()) return ActionResult(false, "Basılı tutma hedefi boş.")
        if (!confirmed && AgentSafetyPolicy.isBlockedTap(query)) {
            return ActionResult(false, "Bu hedef güvenlik nedeniyle engellendi.", fatal = true)
        }
        val target = findTarget(query) ?: return ActionResult(false, "'$query' adlı görünür hedef bulunamadı.")
        service.flashTarget(target.bounds, query)
        val path = Path().apply {
            moveTo(target.bounds.centerX().toFloat(), target.bounds.centerY().toFloat())
        }
        val ok = dispatch(path, 650L)
        return if (ok) ActionResult(true, "'$query' hedefine uzun basma gönderildi.", uiChanged = true)
        else ActionResult(false, "'$query' hedefine uzun basılamadı.")
    }

    suspend fun swipe(directionValue: String): ActionResult {
        val direction = directionOf(directionValue)
        val metrics = service.resources.displayMetrics
        val width = metrics.widthPixels.toFloat()
        val height = metrics.heightPixels.toFloat()
        val path = Path()
        when (direction) {
            "up" -> {
                path.moveTo(width * 0.5f, height * 0.72f)
                path.lineTo(width * 0.5f, height * 0.28f)
            }
            "down" -> {
                path.moveTo(width * 0.5f, height * 0.28f)
                path.lineTo(width * 0.5f, height * 0.72f)
            }
            "left" -> {
                path.moveTo(width * 0.8f, height * 0.5f)
                path.lineTo(width * 0.2f, height * 0.5f)
            }
            else -> {
                path.moveTo(width * 0.2f, height * 0.5f)
                path.lineTo(width * 0.8f, height * 0.5f)
            }
        }
        val ok = dispatch(path, 260L)
        return if (ok) ActionResult(true, "Ekran $direction yönünde kaydırıldı.", uiChanged = true)
        else ActionResult(false, "Kaydırma hareketi başlatılamadı.")
    }

    suspend fun scroll(targetLabel: String, directionValue: String): ActionResult {
        val direction = directionOf(directionValue)
        val root = service.rootInActiveWindow ?: return ActionResult(false, "Aktif ekran bulunamadı.")
        val query = targetLabel.trim()
        val node = findScrollable(root, query, intArrayOf(0))
        if (node != null) {
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            service.flashTarget(bounds, query.ifBlank { "kaydırma alanı" })
            val action = if (direction == "up") AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            if (node.performAction(action)) {
                return ActionResult(true, "Kaydırma komutu gönderildi.", uiChanged = true)
            }
        }
        return swipe(direction)
    }

    /**
     * Types into the focused non-sensitive field. Background mode sets the text at once;
     * live mode inserts it in growing chunks with short pauses so the user sees the
     * characters appear in the real app.
     */
    suspend fun typeText(
        value: String,
        live: Boolean = false,
        onProgress: ((typed: Int, total: Int) -> Unit)? = null
    ): ActionResult {
        val text = value.take(AgentSafetyPolicy.MAX_VALUE_LENGTH)
        if (text.isBlank()) return ActionResult(false, "Yazılacak metin boş.")
        if (!live) {
            val field = focusedEditable()
            val node = field.node ?: return ActionResult(false, field.error ?: "Metin alanı bulunamadı.")
            highlightField(node)
            val ok = setNodeText(node, text)
            return if (ok) ActionResult(true, "Metin giriş komutu gönderildi (${text.length} karakter).", uiChanged = true)
            else ActionResult(false, "Metin alanı yazmayı kabul etmedi.")
        }
        return typeProgressively(text, onProgress, allowReplaceDifferent = true)
    }

    /** Types a prepared code artifact visibly into the focused editor field (live mode). */
    suspend fun typeArtifact(
        fileName: String,
        code: String,
        onProgress: ((typed: Int, total: Int) -> Unit)? = null
    ): ActionResult {
        if (code.isBlank()) return ActionResult(false, "Hazır kod dosyası boş: $fileName")
        if (code.length > MAX_LIVE_CODE_CHARS) {
            return ActionResult(false, "Kod canlı yazmak için çok uzun (${code.length} karakter, en fazla $MAX_LIVE_CODE_CHARS).")
        }
        return typeProgressively(code, onProgress, allowReplaceDifferent = false)
    }

    private suspend fun typeProgressively(
        text: String,
        onProgress: ((typed: Int, total: Int) -> Unit)?,
        allowReplaceDifferent: Boolean
    ): ActionResult {
        val field = focusedEditable()
        var target = field.node ?: return ActionResult(false, field.error ?: "Metin alanı bulunamadı.")
        highlightField(target)
        val total = text.length
        val current = target.text?.toString().orEmpty()
        if (current == text) {
            onProgress?.invoke(total, total)
            return ActionResult(true, "Metin zaten alanda yazılı ($total karakter).", uiChanged = true)
        }
        // Web tabanlı editörlerin (Ace, CodeMirror) odaklı gizli textarea alanı boşken "\n"
        // tutabilir. Yalnızca boşluktan oluşan içerik "boş alan" sayılır; gerçek içerik korunur.
        val effectiveCurrent = if (current.isBlank()) "" else current
        val continuesCurrent = effectiveCurrent.isNotEmpty() && text.startsWith(effectiveCurrent)
        if (!allowReplaceDifferent && effectiveCurrent.isNotEmpty() && !continuesCurrent) {
            return ActionResult(
                false,
                "Odaklı alanda farklı içerik var. Önce CLEAR_TEXT ile temizle, sonra TYPE_ARTIFACT komutunu tekrar kullan."
            )
        }
        var typed = if (continuesCurrent) effectiveCurrent.length else 0
        val chunk = (total / TARGET_TYPING_STEPS).coerceIn(1, MAX_TYPING_CHUNK)
        var updates = 0
        onProgress?.invoke(typed, total)
        while (typed < total) {
            currentCoroutineContext().ensureActive()
            var end = min(total, typed + chunk)
            if (end < total && Character.isHighSurrogate(text[end - 1])) end = min(total, end + 1)
            val prefix = text.substring(0, end)
            var ok = setNodeText(target, prefix)
            if (!ok) {
                // Some editors recreate their input node on every text change; find it again.
                val refreshed = focusedEditable().node
                if (refreshed != null && setNodeText(refreshed, prefix)) {
                    target = refreshed
                    ok = true
                }
            }
            if (!ok) {
                return ActionResult(
                    false,
                    "Editör canlı yazmayı kabul etmedi (ACTION_SET_TEXT reddedildi). Alanın odakta ve düzenlenebilir olduğundan emin ol."
                )
            }
            typed = end
            updates++
            onProgress?.invoke(typed, total)
            if (typed < total) delay(TYPING_CHUNK_DELAY_MS)
        }
        return ActionResult(
            true,
            "Canlı yazıldı: $total karakter, $updates adımda ekranda görünür şekilde alana girildi.",
            uiChanged = true
        )
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun clearText(): ActionResult {
        val field = focusedEditable()
        val node = field.node ?: return ActionResult(false, field.error ?: "Metin alanı bulunamadı.")
        highlightField(node)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (ok) ActionResult(true, "Odaklı alan temizlendi.", uiChanged = true)
        else ActionResult(false, "Alan temizlenemedi.")
    }

    fun copyText(value: String): ActionResult {
        var text = value
        if (text.isBlank()) {
            val field = focusedEditable()
            val node = field.node
                ?: return ActionResult(false, "Kopyalanacak metin boş ve odaklı güvenli bir metin alanı yok.")
            text = node.text?.toString().orEmpty()
            if (text.isBlank()) return ActionResult(false, "Odaklı alan boş.")
        }
        SkyClipboard.lastText = text
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        runCatching { clipboard?.setPrimaryClip(ClipData.newPlainText("ANON SKY", text)) }
        return ActionResult(true, "Panoya kopyalandı (${text.length} karakter).")
    }

    fun pasteText(): ActionResult {
        val field = focusedEditable()
        val node = field.node ?: return ActionResult(false, field.error ?: "Metin alanı bulunamadı.")
        highlightField(node)
        if (node.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            return ActionResult(true, "Panodan yapıştırma komutu gönderildi.", uiChanged = true)
        }
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = runCatching {
            clipboard?.primaryClip?.getItemAt(0)?.coerceToText(service)?.toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: SkyClipboard.lastText.takeIf { it.isNotBlank() }
            ?: return ActionResult(false, "Pano boş veya okunamıyor.")
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, clipText)
        }
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (ok) ActionResult(true, "Panodaki metin alana yazıldı (${clipText.length} karakter).", uiChanged = true)
        else ActionResult(false, "Yapıştırma yapılamadı.")
    }

    fun back(): ActionResult = globalAction(AccessibilityService.GLOBAL_ACTION_BACK, "Geri")

    fun home(): ActionResult = globalAction(AccessibilityService.GLOBAL_ACTION_HOME, "Ana ekran")

    fun recents(): ActionResult = globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS, "Son uygulamalar")

    fun openApp(requested: String): ActionResult {
        val query = requested.trim()
        if (query.isBlank() || query.length > 80) return ActionResult(false, "Uygulama adı geçersiz.")
        val candidates = runCatching {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            service.packageManager.queryIntentActivities(launcher, 0).asSequence()
                .filter { it.activityInfo.packageName != service.packageName }
                .map {
                    it.loadLabel(service.packageManager).toString().trim() to it.activityInfo.packageName
                }
                .filter { it.first.isNotBlank() }
                .distinctBy { it.second }
                .toList()
        }.getOrDefault(emptyList())
        val directPackage = service.packageManager.getLaunchIntentForPackage(query)?.let { query }
        val chosenPackage: String
        val chosenLabel: String
        if (directPackage != null && (candidates.none { it.first.equals(query, ignoreCase = true) })) {
            chosenPackage = directPackage
            chosenLabel = candidates.firstOrNull { it.second == query }?.first ?: query
        } else {
            val exact = candidates.filter { it.first.equals(query, ignoreCase = true) }
            val matches = if (exact.isNotEmpty()) exact else candidates.filter { it.first.contains(query, ignoreCase = true) }
            if (matches.isEmpty()) return ActionResult(false, "'$query' adlı açılabilir uygulama bulunamadı.")
            if (matches.size > 1) {
                return ActionResult(
                    false,
                    "Birden fazla uygulama eşleşti: " + matches.take(5).joinToString(", ") { it.first } +
                        ". Daha kesin bir ad kullan."
                )
            }
            chosenPackage = matches.single().second
            chosenLabel = matches.single().first
        }
        return try {
            val launch = service.packageManager.getLaunchIntentForPackage(chosenPackage)
                ?: return ActionResult(false, "Uygulama başlatma bağlantısı bulunamadı: $chosenLabel")
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            service.startActivity(launch)
            ActionResult(true, "'$chosenLabel' uygulaması açılıyor.", uiChanged = true)
        } catch (error: Exception) {
            ActionResult(false, "'$chosenLabel' uygulaması açılamadı: ${error.message?.take(80)}")
        }
    }

    /** Launchable apps as (label, package); likely editors, file managers, browsers and terminals first. */
    fun installedApps(): List<Pair<String, String>> = runCatching {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = service.packageManager.queryIntentActivities(launcher, 0).asSequence()
            .filter { it.activityInfo.packageName != service.packageName }
            .map { it.loadLabel(service.packageManager).toString().trim() to it.activityInfo.packageName }
            .filter { it.first.isNotBlank() }
            .distinctBy { it.second }
            .toList()
        apps.sortedWith(
            compareByDescending<Pair<String, String>> { (label, pkg) ->
                val key = (label + " " + pkg).lowercase()
                RELEVANT_APP_HINTS.any { key.contains(it) }
            }.thenBy { it.first.lowercase() }
        )
    }.getOrDefault(emptyList())

    fun openUrl(target: String): ActionResult {
        val raw = target.trim()
        if (raw.isBlank()) return ActionResult(false, "Açılacak adres veya arama metni boş.")
        val url = when {
            raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true) -> raw
            raw.startsWith("www.", ignoreCase = true) || (raw.contains('.') && !raw.contains(' ')) -> "https://$raw"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(raw, "UTF-8")
        }
        return try {
            service.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ActionResult(true, "Tarayıcıda açılıyor: $url", uiChanged = true)
        } catch (error: Exception) {
            ActionResult(false, "Tarayıcı açılamadı: ${error.message?.take(80)}")
        }
    }

    fun openSettings(target: String): ActionResult {
        val key = target.trim().lowercase()
        val action = when {
            key.contains("wifi") || key.contains("internet") || key.contains("ağ") -> Settings.ACTION_WIFI_SETTINGS
            key.contains("bluetooth") -> Settings.ACTION_BLUETOOTH_SETTINGS
            key.contains("app") || key.contains("uygulama") -> Settings.ACTION_APPLICATION_SETTINGS
            key.contains("access") || key.contains("erişim") -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            key.contains("display") || key.contains("ekran") -> Settings.ACTION_DISPLAY_SETTINGS
            key.contains("sound") || key.contains("ses") -> Settings.ACTION_SOUND_SETTINGS
            key.contains("battery") || key.contains("pil") -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return try {
            service.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ActionResult(true, "Ayarlar açılıyor: ${key.ifBlank { "genel" }}", uiChanged = true)
        } catch (error: Exception) {
            runCatching {
                service.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            ActionResult(false, "İstenen ayar ekranı açılamadı: ${error.message?.take(80)}")
        }
    }

    suspend fun drag(fromLabel: String, toLabel: String): ActionResult {
        val fromQuery = fromLabel.trim()
        val toQuery = toLabel.trim()
        if (fromQuery.isBlank() || toQuery.isBlank()) {
            return ActionResult(false, "Sürükleme için kaynak (target) ve hedef (value) etiketi gerekli.")
        }
        val from = findTarget(fromQuery) ?: return ActionResult(false, "'$fromQuery' adlı sürüklenecek hedef bulunamadı.")
        val to = findTarget(toQuery) ?: return ActionResult(false, "'$toQuery' adlı hedef bulunamadı.")
        service.flashTarget(to.bounds, "$fromQuery → $toQuery")
        val path = Path().apply {
            moveTo(from.bounds.centerX().toFloat(), from.bounds.centerY().toFloat())
            lineTo(to.bounds.centerX().toFloat(), to.bounds.centerY().toFloat())
        }
        val ok = dispatch(path, 950L)
        return if (ok) ActionResult(true, "'$fromQuery' öğesi '$toQuery' üzerine sürüklendi.", uiChanged = true)
        else ActionResult(false, "Sürükleme hareketi başlatılamadı.")
    }

    /** Swipes upward from a screen point (used to dismiss a Recents card when root is absent). */
    suspend fun swipeUpFrom(x: Float, y: Float): Boolean {
        val screenHeight = service.resources.displayMetrics.heightPixels.toFloat()
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x, (y - screenHeight * 0.38f).coerceAtLeast(8f))
        }
        return dispatch(path, 240L)
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun globalAction(action: Int, label: String): ActionResult {
        val ok = service.performGlobalAction(action)
        return if (ok) ActionResult(true, "$label komutu gönderildi.", uiChanged = true)
        else ActionResult(false, "$label komutu gönderilemedi.")
    }

    private data class Target(val node: AccessibilityNodeInfo, val bounds: Rect)

    private fun findTarget(query: String): Target? {
        val root = service.rootInActiveWindow ?: return null
        val exact = mutableListOf<AccessibilityNodeInfo>()
        collectMatches(root, query, exactOnly = true, exact, intArrayOf(0))
        val candidates = if (exact.isNotEmpty()) exact else mutableListOf<AccessibilityNodeInfo>().also {
            collectMatches(root, query, exactOnly = false, it, intArrayOf(0))
        }
        if (candidates.isEmpty()) return null
        for (candidate in candidates) {
            val node = if (candidate.isClickable) candidate else findClickableAncestor(candidate) ?: candidate
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() > 0 && bounds.height() > 0) return Target(node, bounds)
        }
        return null
    }

    private fun collectMatches(
        node: AccessibilityNodeInfo,
        query: String,
        exactOnly: Boolean,
        output: MutableList<AccessibilityNodeInfo>,
        visited: IntArray
    ) {
        if (visited[0]++ >= MAX_MATCH_NODES || output.size >= MAX_MATCHES) return
        if (node.isVisibleToUser && !node.isPassword) {
            val text = node.text?.toString().orEmpty()
            val description = node.contentDescription?.toString().orEmpty()
            val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
            val matches = if (exactOnly) {
                text.equals(query, ignoreCase = true) ||
                    description.equals(query, ignoreCase = true) ||
                    viewId.equals(query, ignoreCase = true)
            } else {
                text.contains(query, ignoreCase = true) ||
                    description.contains(query, ignoreCase = true) ||
                    viewId.contains(query, ignoreCase = true)
            }
            if (matches) output += node
        }
        for (index in 0 until node.childCount) {
            if (visited[0] >= MAX_MATCH_NODES || output.size >= MAX_MATCHES) break
            node.getChild(index)?.let { collectMatches(it, query, exactOnly, output, visited) }
        }
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var parent = node.parent
        var depth = 0
        while (parent != null && depth++ < 5) {
            if (parent.isVisibleToUser && parent.isClickable) return parent
            parent = parent.parent
        }
        return null
    }

    private fun findScrollable(node: AccessibilityNodeInfo, query: String, visited: IntArray): AccessibilityNodeInfo? {
        if (visited[0]++ >= MAX_MATCH_NODES) return null
        val label = node.text?.toString().orEmpty() + " " + node.contentDescription?.toString().orEmpty()
        if (node.isVisibleToUser && node.isScrollable &&
            (query.isBlank() || label.contains(query, ignoreCase = true))
        ) return node
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { child -> findScrollable(child, query, visited)?.let { return it } }
        }
        return null
    }

    private data class FieldResult(val node: AccessibilityNodeInfo?, val error: String?)

    private fun focusedEditable(): FieldResult {
        val root = service.rootInActiveWindow ?: return FieldResult(null, "Aktif ekran bulunamadı.")
        val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }
            ?: findEditableFocus(root, intArrayOf(0))
            ?: return FieldResult(null, "Odaklı bir metin alanı yok. Önce hedef alana TAP ile dokun.")
        if (!node.isVisibleToUser || !node.isEditable || node.isPassword) {
            return FieldResult(null, "Odaklanan alan güvenli metin girişi için uygun değil.")
        }
        val label = listOf(
            node.text?.toString().orEmpty(),
            node.contentDescription?.toString().orEmpty(),
            node.hintText?.toString().orEmpty(),
            node.viewIdResourceName.orEmpty()
        ).joinToString(" ")
        if (AgentSafetyPolicy.isSensitiveField(label)) {
            return FieldResult(null, "Hassas bilgi alanlarına metin girilmez veya okunmaz.")
        }
        return FieldResult(node, null)
    }

    /** Fallback for WebView/Compose screens where findFocus(FOCUS_INPUT) returns a wrapper node. */
    private fun findEditableFocus(node: AccessibilityNodeInfo, visited: IntArray): AccessibilityNodeInfo? {
        if (visited[0]++ >= MAX_MATCH_NODES) return null
        if (node.isFocused && node.isEditable && node.isVisibleToUser) return node
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { child -> findEditableFocus(child, visited)?.let { return it } }
        }
        return null
    }

    private fun highlightField(node: AccessibilityNodeInfo) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        service.flashTarget(bounds, "metin alanı")
    }

    private fun directionOf(value: String): String {
        val v = value.lowercase().trim()
        return when {
            v.contains("up") || v.contains("yukar") || v.contains("yukarı") || v.contains("hoch") || v.contains("haut") -> "up"
            v.contains("down") || v.contains("aşağ") || v.contains("asag") || v.contains("runter") -> "down"
            v.contains("left") || v.contains("sol") || v.contains("links") || v.contains("gauche") -> "left"
            v.contains("right") || v.contains("sağ") || v.contains("sag") || v.contains("rechts") || v.contains("droite") -> "right"
            else -> "up"
        }
    }

    private suspend fun gestureTap(x: Float, y: Float, duration: Long): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatch(path, duration)
    }

    private suspend fun dispatch(path: Path, duration: Long): Boolean = suspendCancellableCoroutine { continuation ->
        val stroke = GestureDescription.StrokeDescription(path, 0L, duration)
        val description = GestureDescription.Builder().addStroke(stroke).build()
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (continuation.isActive) continuation.resume(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (continuation.isActive) continuation.resume(false)
            }
        }
        val accepted = runCatching { service.dispatchGesture(description, callback, null) }.getOrDefault(false)
        if (!accepted && continuation.isActive) continuation.resume(false)
    }

    private companion object {
        const val MAX_MATCH_NODES = 400
        const val MAX_MATCHES = 12
        const val TARGET_TYPING_STEPS = 45
        const val MAX_TYPING_CHUNK = 1400
        const val TYPING_CHUNK_DELAY_MS = 35L
        const val MAX_LIVE_CODE_CHARS = 120_000

        val RELEVANT_APP_HINTS = listOf(
            "code", "edit", "kod", "file", "dosya", "explorer", "manager", "yönetici",
            "browser", "chrome", "tarayıcı", "firefox", "terminal", "termux", "github",
            "acode", "spck", "treb", "squircle", "solid", "cx ", "x-plore", "total commander",
            "notepad", "kodex", "studio", "python", "play store", "market"
        )
    }
}
