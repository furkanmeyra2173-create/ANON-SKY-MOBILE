package com.anon.sky.control.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.anon.sky.agent.AgentAction
import com.anon.sky.agent.AgentStep
import com.anon.sky.agent.AgentBrainResult
import com.anon.sky.agent.CodeGenerationResult
import com.anon.sky.agent.AIProvider
import com.anon.sky.agent.MultiProviderBrain
import com.anon.sky.agent.ProviderKeyStore
import com.anon.sky.voice.VoiceAgentController
import com.anon.sky.voice.VoiceResponseEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Inspects visible UI only after an explicit in-app request. */
class SkyAccessibilityService : AccessibilityService() {
    private val agentScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var orbitController: OrbitFloatingController? = null
    private var voiceController: VoiceAgentController? = null
    private var voiceResponseEngine: VoiceResponseEngine? = null
    private var microphoneArmed = false
    private var activeTaskJob: Job? = null
    private val agentBrain by lazy {
        val keyStore = ProviderKeyStore(this)
        MultiProviderBrain(keyStore) {
            AIProvider.fromName(
                getSharedPreferences("anon_sky_settings", MODE_PRIVATE)
                    .getString("selected_provider", null)
            )
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityRuntime.attach(this)
        voiceResponseEngine = VoiceResponseEngine(this)
        voiceController = VoiceAgentController(
            context = this,
            onListeningChanged = { },
            onPartialResult = { },
            onFinalResult = { transcript, language ->
                activeTaskJob?.cancel()
                activeTaskJob = agentScope.launch { runAutonomousTask(transcript, language) }
            },
            onLanguageDetected = { },
            onError = { message -> voiceResponseEngine?.speak(message, null) }
        )
        orbitController = OrbitFloatingController(
            context = this,
            onMicToggle = {
                microphoneArmed = !microphoneArmed
                orbitController?.setMicEnabled(microphoneArmed)
                if (!microphoneArmed) voiceController?.stopListening()
            },
            onStop = {
                activeTaskJob?.cancel()
                activeTaskJob = null
                voiceController?.stopListening()
                voiceResponseEngine?.stop()
            },
            onRun = {
                if (!microphoneArmed) {
                    voiceResponseEngine?.speak("Önce mikrofonu aç.", null)
                } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    voiceResponseEngine?.speak("Mikrofon izni için ANON SKY uygulamasını açıp izin vermelisin.", null)
                } else {
                    voiceController?.startListening()
                }
            }
        ).also { it.show() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Events are intentionally not inspected or stored.
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        activeTaskJob?.cancel()
        activeTaskJob = null
        orbitController?.destroy()
        orbitController = null
        voiceController?.destroy()
        voiceController = null
        voiceResponseEngine?.shutdown()
        voiceResponseEngine = null
        agentScope.cancel()
        AccessibilityRuntime.detach(this)
        super.onDestroy()
    }

    private fun detectRequestedCodeLanguage(request: String): String? {
        val text = request.lowercase()
        val codingIntent = listOf("kodla", "kod yaz", "code", "programla", "program yaz", "kaynak kod", "source code").any { text.contains(it) }
        val language = when {
            text.contains("html") || text.contains("htm") -> "HTML"
            text.contains("javascript") || text.contains("java script") -> "JavaScript"
            text.contains("typescript") -> "TypeScript"
            text.contains("python") -> "Python"
            text.contains("kotlin") -> "Kotlin"
            text.contains("c++") || text.contains("cpp") -> "C++"
            text.contains("c#") || text.contains("csharp") -> "C#"
            text.contains("rust") -> "Rust"
            text.contains("php") -> "PHP"
            text.contains("sql") -> "SQL"
            text.contains("css") -> "CSS"
            else -> null
        }
        return language?.takeIf { codingIntent || text.contains("html") || text.contains("python") || text.contains("kotlin") || text.contains("c++") }
    }

    /**
     * Bounded observe -> plan -> act -> observe loop.
     * Runs only after an explicit user voice command; destructive/high-impact
     * UI targets and sensitive text fields remain blocked by local checks.
     */
    internal fun submitVoiceTask(transcript: String, language: String?): Boolean {
        if (transcript.isBlank()) return false
        activeTaskJob?.cancel()
        activeTaskJob = agentScope.launch { runAutonomousTask(transcript, language) }
        return true
    }

    private suspend fun runAutonomousTask(transcript: String, language: String?) {
        val actionHistory = mutableListOf<String>()
        var observation = inspectForegroundWindow()
        voiceResponseEngine?.speak("Görevi planlıyorum.", language)
        val codeLanguage = detectRequestedCodeLanguage(transcript)
        val codeArtifact: CodeGenerationResult? = if (codeLanguage != null) {
            voiceResponseEngine?.speak("Kodlama ajanı kaynak dosyayı hazırlıyor.", language)
            try {
                agentBrain.generateCode(transcript, codeLanguage)
            } catch (error: Exception) {
                voiceResponseEngine?.speak(
                    "Kod üretimi tamamlanamadı: " + (error.message ?: "bilinmeyen hata"),
                    language
                )
                return
            }
        } else null
        if (codeArtifact != null && codeArtifact.code.length > MAX_INPUT_LENGTH) {
            voiceResponseEngine?.speak(
                "Üretilen kod tek bir ekranda güvenli şekilde yazılamayacak kadar büyük. Code Mode çalışma alanını kullan.",
                language
            )
            return
        }
        repeat(MAX_AUTONOMOUS_TURNS) { turn ->
            if (!currentCoroutineContext().isActive) return
            when (val result = agentBrain.analyzeTaskStep(
                originalTask = transcript,
                screenObservation = observation,
                recentActions = actionHistory.joinToString("\n"),
                detectedLanguage = language,
                preparedFileName = codeArtifact?.fileName,
                preparedCode = codeArtifact?.code
            )) {
                AgentBrainResult.NotConfigured -> {
                    voiceResponseEngine?.speak("Seçili AI sağlayıcısının API anahtarı kayıtlı değil.", language)
                    return
                }
                is AgentBrainResult.Failure -> {
                    voiceResponseEngine?.speak(result.message, language)
                    return
                }
                is AgentBrainResult.Success -> {
                    val plan = result.plan
                    val step = plan.steps.firstOrNull()
                    if (step == null || step.action == AgentAction.NONE) {
                        voiceResponseEngine?.speak(plan.reply.ifBlank { "Görev tamamlandı veya başka işlem gerekmiyor." }, plan.language)
                        return
                    }
                    val resultText = when (step.action) {
                        AgentAction.WAIT -> {
                            val waitMs = step.value.toLongOrNull()?.coerceIn(250L, 5_000L) ?: 700L
                            delay(waitMs)
                            "Bekleme tamamlandı."
                        }
                        AgentAction.OPEN_APP, AgentAction.INSPECT_SCREEN, AgentAction.TAP,
                        AgentAction.SCROLL -> executeApprovedStep(step)
                        AgentAction.TYPE_TEXT -> typeTextProgressively(step.value)
                        AgentAction.NONE -> "İşlem yok."
                    }
                    actionHistory += (turn + 1).toString() + ". " + step.action + ": " + step.description + " -> " + resultText
                    val failed = listOf(
                        "bulunamadı", "açılamadı", "tıklanamadı", "yazmayı kabul etmedi",
                        "uygun değil", "güvenlik nedeniyle", "dokunulmadı", "engellendi",
                        "aktif ekran bulunamadı", "erişilebilirlik servisine bağlı değil"
                    ).any { resultText.contains(it, ignoreCase = true) }
                    if (failed) {
                        voiceResponseEngine?.speak("İşlem burada durduruldu: " + resultText, plan.language)
                        return
                    }
                    delay(ACTION_SETTLE_DELAY_MS)
                    observation = inspectForegroundWindow()
                    if (observation.startsWith("Aktif pencerenin arayüz bilgisi alınamadı")) {
                        voiceResponseEngine?.speak("Ekran durumu okunamadığı için güvenli şekilde durdum.", plan.language)
                        return
                    }
                }
            }
        }
        voiceResponseEngine?.speak("Güvenlik sınırı nedeniyle görev için ayrılan adım sayısına ulaştım. Son ekranı kontrol et; devam komutu verebilirsin.", language)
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

    /**
     * Fills a focused, non-sensitive editor in visible chunks so the user can
     * watch long source text appear instead of receiving one opaque bulk update.
     */
    private suspend fun typeTextProgressively(value: String): String {
        val text = value.take(MAX_INPUT_LENGTH)
        if (text.isBlank()) return "Yazılacak metin boş."
        var lastResult = ""
        val chunkSize = 96
        var end = minOf(chunkSize, text.length)
        while (end <= text.length) {
            lastResult = setTextInFocusedField(text.substring(0, end))
            if (!lastResult.contains("komutu gönderildi", ignoreCase = true)) return lastResult
            if (end == text.length) break
            delay(22L)
            end = minOf(end + chunkSize, text.length)
        }
        return "Kod/metin ekranda kademeli olarak yazıldı. Sonuç: " + lastResult
    }

    private fun setTextInFocusedField(value: String): String {
        val text = value.take(MAX_INPUT_LENGTH)
        if (text.isBlank()) return "Yazılacak metin boş."
        val root = rootInActiveWindow ?: return "Aktif ekran bulunamadı."
        val field = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return "Önce hedef metin alanına kendin dokunup odakla."
        if (!field.isVisibleToUser || !field.isEditable || field.isPassword) return "Odaklanan alan güvenli metin girişi için uygun değil."
        val fieldLabel = listOf(field.text?.toString().orEmpty(), field.contentDescription?.toString().orEmpty(), field.hintText?.toString().orEmpty(), field.viewIdResourceName.orEmpty()).joinToString(" ").lowercase()
        val sensitive = listOf("password", "passcode", "pin", "otp", "verification code", "credit card", "card number", "cvv", "iban", "bank", "şifre", "parola", "doğrulama kodu", "kart numarası", "passwort", "sicherheitscode", "kartennummer", "tan")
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
            "satın al", "öde", "havale", "onayla", "sipariş", "löschen", "entfernen",
            "senden", "verschicken", "kaufen", "bezahlen", "überweisen", "bestätigen",
            "bestellen", "anmelden", "abmelden", "passwort", "supprimer", "envoyer",
            "acheter", "payer", "confirmer", "commande", "yes", "ja", "okay", "ok",
            "continue", "weiter", "fortfahren", "ersetzen", "überschreiben", "replace",
            "overwrite", "sicherheitscode", "kartennummer", "tan", "pin"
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
        if (node.isVisibleToUser && !node.isPassword) {
            val kind = node.className?.toString()?.substringAfterLast('.') ?: "View"
            // Editable field contents are never read. Only safe UI metadata is exposed.
            val label = if (node.isEditable) {
                node.hintText?.toString()?.takeIf { it.isNotBlank() }
                    ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
                    ?: node.viewIdResourceName?.substringAfterLast('/')
                    ?: "düzenlenebilir alan (içerik okunmadı)"
            } else {
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }
            if (label != null) {
                val flags = buildList {
                    if (node.isClickable) add("tıklanabilir")
                    if (node.isScrollable) add("kaydırılabilir")
                    if (node.isEditable) add("düzenlenebilir; içerik gizli")
                    if (node.isCheckable) add("seçilebilir")
                    if (node.isChecked) add("seçili")
                }.joinToString(", ")
                output += "• [" + kind + "] " + label.take(MAX_LABEL_LENGTH) +
                    if (flags.isNotEmpty()) " — " + flags else ""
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
        const val MAX_INPUT_LENGTH = 12_000
        const val MAX_AUTONOMOUS_TURNS = 12
        const val ACTION_SETTLE_DELAY_MS = 650L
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
    fun submitVoiceTask(transcript: String, language: String?): Boolean =
        activeService?.submitVoiceTask(transcript, language) ?: false
    fun executeApprovedStep(step: AgentStep): String = activeService?.executeApprovedStep(step)
        ?: "ANON SKY erişilebilirlik servisine bağlı değil. Android ayarlarından etkinleştir."
}
