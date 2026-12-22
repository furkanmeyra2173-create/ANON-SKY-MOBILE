package com.anon.sky.control.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.anon.sky.agent.AgentAction
import com.anon.sky.agent.AgentStep

/** Inspects visible UI only after an explicit in-app request. */
class SkyAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityRuntime.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Events are intentionally not inspected or stored.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        AccessibilityRuntime.detach(this)
        super.onDestroy()
    }

    internal fun inspectForegroundWindow(): String {
        val root = rootInActiveWindow
            ?: return "Aktif pencerenin arayüz bilgisi alınamadı."
        val packageName = root.packageName?.toString() ?: "Bilinmeyen uygulama"
        val rows = mutableListOf<String>()
        val visited = intArrayOf(0)
        collectVisibleNodes(root, rows, visited)
        if (rows.isEmpty()) return "Uygulama: $packageName\nGörünür ve okunabilir arayüz öğesi bulunamadı."
        return buildString {
            appendLine("Uygulama: $packageName")
            appendLine("Bulunan öğe: ${rows.size}")
            append(rows.joinToString("\n"))
        }
    }


    internal fun executeApprovedStep(step: AgentStep): String {
        return when (step.action) {
            AgentAction.INSPECT_SCREEN -> inspectForegroundWindow()
            AgentAction.TAP -> tapVisibleTarget(step.target)
            AgentAction.SCROLL -> scrollVisibleTarget(step.target, step.value)
            AgentAction.WAIT -> "Bekleme adımı şu an otomatik yürütülmüyor."
            AgentAction.OPEN_APP -> "Uygulama açma bu sürümde henüz etkin değil."
            AgentAction.TYPE_TEXT -> "Metin yazma güvenlik nedeniyle bu sürümde etkin değil."
            AgentAction.NONE -> "Boş işlem yürütülemez."
        }
    }

    private fun tapVisibleTarget(target: String): String {
        val query = target.trim()
        if (query.isBlank()) return "Dokunma hedefi boş. İşlem yapılmadı."
        val blocked = listOf(
            "send", "submit", "delete", "remove", "purchase", "buy", "pay",
            "transfer", "confirm", "place order", "checkout", "login", "log in",
            "sign in", "sign out", "password", "şifre", "sil", "gönder",
            "satın al", "öde", "havale", "onayla", "sipariş"
        )
        if (blocked.any { query.contains(it, ignoreCase = true) }) {
            return "Bu hedef hassas veya geri alınamaz bir işlem olabilir. Güvenlik nedeniyle dokunulmadı."
        }
        val root = rootInActiveWindow ?: return "Aktif ekran bulunamadı."
        val node = findClickableTarget(root, query, intArrayOf(0))
            ?: return "'$query' adlı tıklanabilir hedef bulunamadı."
        val success = node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        return if (success) "'$query' hedefi için dokunma komutu gönderildi."
        else "'$query' hedefi tıklanamadı."
    }

    private fun findClickableTarget(
        node: AccessibilityNodeInfo,
        query: String,
        visited: IntArray
    ): AccessibilityNodeInfo? {
        if (visited[0]++ >= MAX_NODES) return null
        if (node.isVisibleToUser && !node.isPassword) {
            val text = node.text?.toString().orEmpty()
            val description = node.contentDescription?.toString().orEmpty()
            val matches = text.equals(query, ignoreCase = true) ||
                description.equals(query, ignoreCase = true)
            if (matches) {
                if (node.isClickable) return node
                for (index in 0 until node.childCount) {
                    node.getChild(index)?.let { child ->
                        findClickableTarget(child, query, visited)?.let { return it }
                    }
                }
                // Walk upward only within the matched node's parent chain.
                return findClickableAncestor(node)
            }
        }
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { child ->
                findClickableTarget(child, query, visited)?.let { return it }
            }
        }
        return null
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

    private fun scrollVisibleTarget(target: String, direction: String): String {
        val root = rootInActiveWindow ?: return "Aktif ekran bulunamadı."
        val query = target.trim()
        val node = findScrollableTarget(root, query, intArrayOf(0))
            ?: return "Kaydırılabilir hedef bulunamadı."
        val backwards = direction.contains("back", ignoreCase = true) ||
            direction.contains("up", ignoreCase = true) ||
            direction.contains("geri", ignoreCase = true)
        val action = if (backwards) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val success = node.performAction(action)
        return if (success) "Kaydırma komutu gönderildi." else "Ekran kaydırılamadı."
    }

    private fun findScrollableTarget(
        node: AccessibilityNodeInfo,
        query: String,
        visited: IntArray
    ): AccessibilityNodeInfo? {
        if (visited[0]++ >= MAX_NODES) return null
        val label = node.text?.toString().orEmpty() + " " +
            node.contentDescription?.toString().orEmpty()
        if (node.isVisibleToUser && node.isScrollable &&
            (query.isBlank() || label.contains(query, ignoreCase = true))) return node
        for (index in 0 until node.childCount) {
            node.getChild(index)?.let { child ->
                findScrollableTarget(child, query, visited)?.let { return it }
            }
        }
        return null
    }

    private fun collectVisibleNodes(node: AccessibilityNodeInfo, output: MutableList<String>, visited: IntArray) {
        if (visited[0] >= MAX_NODES || output.size >= MAX_RESULTS) return
        visited[0]++
        // Password and editable fields are excluded from this first milestone.
        if (node.isVisibleToUser && !node.isPassword && !node.isEditable) {
            val label = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (label != null) {
                val kind = node.className?.toString()?.substringAfterLast('.') ?: "View"
                val flags = buildList {
                    if (node.isClickable) add("tıklanabilir")
                    if (node.isScrollable) add("kaydırılabilir")
                    if (node.isCheckable) add("seçilebilir")
                    if (node.isChecked) add("seçili")
                }.joinToString(", ")
                output += "• [$kind] ${label.take(MAX_LABEL_LENGTH)}" +
                    if (flags.isNotEmpty()) " — $flags" else ""
            }
        }
        for (index in 0 until node.childCount) {
            if (visited[0] >= MAX_NODES || output.size >= MAX_RESULTS) break
            node.getChild(index)?.let { collectVisibleNodes(it, output, visited) }
        }
    }

    private companion object {
        const val MAX_NODES = 250
        const val MAX_RESULTS = 60
        const val MAX_LABEL_LENGTH = 180
    }
}

object AccessibilityRuntime {
    @Volatile private var activeService: SkyAccessibilityService? = null
    val isConnected: Boolean get() = activeService != null
    internal fun attach(service: SkyAccessibilityService) { activeService = service }
    internal fun detach(service: SkyAccessibilityService) {
        if (activeService === service) activeService = null
    }
    fun inspectActiveWindow(): String? = activeService?.inspectForegroundWindow()
    fun executeApprovedStep(step: AgentStep): String = activeService?.executeApprovedStep(step)
        ?: "ANON SKY erişilebilirlik servisine bağlı değil. Android ayarlarından etkinleştir."
}
