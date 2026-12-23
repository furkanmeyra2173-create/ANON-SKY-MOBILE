package com.anon.sky.device

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.anon.sky.core.AgentSafetyPolicy
import java.util.concurrent.atomic.AtomicLong

data class ScreenElement(
    val role: String,
    val label: String,
    val editableContent: String?,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val checkable: Boolean,
    val checked: Boolean,
    val bounds: Rect
) {
    fun describe(): String = buildString {
        append(role)
        if (label.isNotBlank()) append(" \"").append(label.replace('\n', ' ').take(120)).append("\"")
        if (!editableContent.isNullOrBlank()) {
            append(" (içerik: \"").append(editableContent.replace('\n', ' ').take(100)).append("\")")
        }
        val flags = buildList {
            if (clickable) add("tıklanabilir")
            if (editable) add("düzenlenebilir")
            if (scrollable) add("kaydırılabilir")
            if (checkable) add(if (checked) "seçili" else "seçilebilir")
        }
        if (flags.isNotEmpty()) append(" (").append(flags.joinToString(", ")).append(")")
    }
}

data class ScreenSnapshot(
    val packageName: String,
    val appLabel: String,
    val elements: List<ScreenElement>,
    val errors: List<String>,
    val signature: Long
) {
    fun toPrompt(): String = buildString {
        appendLine("Uygulama: $appLabel ($packageName)")
        if (elements.isEmpty()) {
            appendLine("Görünür ve okunabilir arayüz öğesi yok.")
        } else {
            appendLine("Ekrandaki öğeler (${elements.size}):")
            elements.forEachIndexed { index, element -> appendLine("[${index + 1}] ${element.describe()}") }
        }
        if (errors.isNotEmpty()) {
            appendLine("Ekranda görünen olası hata mesajları:")
            errors.forEach { appendLine("! $it") }
        }
    }
}

/**
 * Reads the visible accessibility tree on demand. Password and other sensitive
 * fields are never read. Editable text of ordinary fields is included (bounded)
 * so the agent can inspect and correct text/code in third-party editors.
 */
class ScreenReader(private val service: AccessibilityService) {
    private val events = AtomicLong(0L)

    fun incrementEvents() {
        events.incrementAndGet()
    }

    fun eventCounter(): Long = events.get()

    fun snapshot(): ScreenSnapshot {
        val root = service.rootInActiveWindow
            ?: return ScreenSnapshot("bilinmiyor", "Bilinmeyen ekran", emptyList(), emptyList(), events.get())
        val pkg = root.packageName?.toString() ?: "bilinmiyor"
        val appLabel = runCatching {
            val info = service.packageManager.getApplicationInfo(pkg, 0)
            service.packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
        val elements = mutableListOf<ScreenElement>()
        collect(root, elements, intArrayOf(0))
        val errors = elements
            .filter { !it.editable && ERROR_PATTERN.containsMatchIn(it.label) }
            .map { it.label.replace('\n', ' ').take(140) }
            .distinct()
            .take(3)
        return ScreenSnapshot(pkg, appLabel, elements, errors, events.get())
    }

    private fun collect(node: AccessibilityNodeInfo, output: MutableList<ScreenElement>, visited: IntArray) {
        if (visited[0] >= MAX_NODES || output.size >= MAX_RESULTS) return
        visited[0]++
        if (node.isVisibleToUser) {
            val role = node.className?.toString()?.substringAfterLast('.') ?: "View"
            val rawText = node.text?.toString()?.trim().orEmpty()
            val description = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = node.hintText?.toString()?.trim().orEmpty()
            val viewId = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
            val identifier = listOf(rawText, description, hint, viewId).joinToString(" ")
            val sensitive = node.isPassword || AgentSafetyPolicy.isSensitiveField(identifier)
            if (!sensitive) {
                val label: String
                val editableContent: String?
                if (node.isEditable) {
                    label = hint.ifEmpty { description.ifEmpty { viewId.ifEmpty { "metin alanı" } } }
                    editableContent = rawText.take(200).takeIf { it.isNotBlank() }
                } else {
                    label = rawText.ifEmpty { description }
                        .ifEmpty { if (node.isClickable) viewId else "" }
                    editableContent = null
                }
                val clickable = node.isClickable || hasClickableAncestor(node)
                if (label.isNotBlank() || node.isEditable) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    output += ScreenElement(
                        role = role,
                        label = label,
                        editableContent = editableContent,
                        clickable = clickable,
                        editable = node.isEditable,
                        scrollable = node.isScrollable,
                        checkable = node.isCheckable,
                        checked = runCatching { node.isChecked }.getOrDefault(false),
                        bounds = bounds
                    )
                }
            }
        }
        for (index in 0 until node.childCount) {
            if (visited[0] >= MAX_NODES || output.size >= MAX_RESULTS) break
            node.getChild(index)?.let { collect(it, output, visited) }
        }
    }

    private fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var parent = node.parent
        var depth = 0
        while (parent != null && depth++ < 3) {
            if (parent.isClickable) return true
            parent = parent.parent
        }
        return false
    }

    private companion object {
        const val MAX_NODES = 400
        const val MAX_RESULTS = 80
        val ERROR_PATTERN = Regex(
            "(?i)\\b(error|failed|failure|hata|başarısız|bulunamadı|çöktü|has stopped|try again|tekrar dene|geçersiz|invalid|denied|izin verilmedi|exception|not found|unavailable)\\b"
        )
    }
}
