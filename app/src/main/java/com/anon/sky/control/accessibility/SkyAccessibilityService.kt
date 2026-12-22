package com.anon.sky.control.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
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
            AgentAction.WAIT -> "Bekleme adımı görev motoru tarafından yönetilir."
            AgentAction.OPEN_APP -> openInstalledApp(step.target)
            AgentAction.TYPE_TEXT -> setTextInFocusedField(step.value)
            AgentAction.NONE -> "Boş işlem yürütülemez."
        }
    }

    private fun openInstalledApp(requestedLabel: String): String {
        val query = requestedLabel.trim()
        if (query.isBlank() || query.length > 80) return "Uygulama adı geçersiz."
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = packageManager.queryIntentActivities(launcher, 0).asSequence()
            .filter { it.activityInfo.packageName != packageName }
            .map { it.loadLabel(packageManager).toString().trim() to it.activityInfo.packageName }
            .filter { it.first.isNotBlank() }.distinctBy { it.second }.toList()
        val exact = candidates.filter { it.first.equals(query, ignoreCase = true) }
        val matches = if (exact.isNotEmpty()) exact else candidates.filter { it.first.contains(query, ignoreCase = true) }
        if (matches.size != 1) return if (matches.isEmpty()) "'$query' adlı açılabilir uygulama bulunamadı." else "Birden fazla uygulama eşleşti. Daha kesin uygulama adı söyle."
        val selected = matches.single()
        return try {
            val launchIntent = packageManager.getLaunchIntentForPackage(selected.second) ?: return "Uygulama başlatma bağlantısı bulunamadı."
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            "'${selected.first}' uygulamasını açma komutu gönderildi. Açıldığını doğrulamak için ekranı kontrol et."
        } catch (_: Exception) { "'${selected.first}' uygulaması açılamadı." }
    }

    private fun setTextInFocusedField(value: String): String {
        val text = value.take(MAX_INPUT_LENGTH)
        if (text.isBlank()) return "Yazılacak metin boş."
        val root = rootInActiveWindow ?: return "Aktif ekran bulunamadı."
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return "Önce hedef metin alanına kendin dokunup odakla."
        if (!field.isVisibleToUser || !field.isEditable || field.isPassword) return "Odaklanan alan güvenli metin girişi için uygun değil."
        val fieldLabel = listOf(field.text?.toString().orEmpty(), field.contentDescription?.toString().orEmpty(), field.hintText?.toString().orEmpty(), field.viewIdResourceName.orEmpty()).joinToString(" ").lowercase()
        val sensitive = listOf("password", "passcode", "pin", "otp", "verification code", "credit card", "card number", "cvv", "iban", "bank", "şifre", "parola", "doğrulama kodu", "kart numarası")
        if (sensitive.any { fieldLabel.contains(it) }) return "Hassas bilgi alanlarına metin girilmez."
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        val changed = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return if (changed) "Metin giriş komutu gönderildi. Sonucu ekranda doğrula." else "Metin alanı yazmayı kabul etmedi."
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
        const val MAX_INPUT_LENGTH = 240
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
