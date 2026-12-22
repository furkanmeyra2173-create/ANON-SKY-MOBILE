package com.anon.sky.control.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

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
}
