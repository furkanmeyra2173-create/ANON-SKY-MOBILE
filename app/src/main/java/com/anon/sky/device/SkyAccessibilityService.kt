package com.anon.sky.device

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import com.anon.sky.ai.GitHubClient
import com.anon.sky.ai.MultiProviderBrain
import com.anon.sky.ai.SecureKeyStore
import com.anon.sky.core.ChatRole
import com.anon.sky.core.MicrophoneState
import com.anon.sky.core.TaskHistoryStore
import com.anon.sky.files.WorkspaceStore
import com.anon.sky.voice.MicrophoneSession
import com.anon.sky.voice.VoiceAgentController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * Thin accessibility service: wires the screen reader, task engine, overlay, conversation
 * store and the persistent microphone session together.
 *
 * The microphone session and the task engine are separate: finishing, failing, pausing or
 * stopping a task never turns the microphone off. AI replies are written text only; the app
 * never speaks.
 */
class SkyAccessibilityService : AccessibilityService() {
    private lateinit var screenReader: ScreenReader
    private lateinit var taskEngine: TaskEngine
    private lateinit var overlay: OrbitOverlay
    private lateinit var voiceController: VoiceAgentController
    private lateinit var micSession: MicrophoneSession
    private var orbitVisible = false
    private var serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onServiceConnected() {
        super.onServiceConnected()
        cleanupComponents()
        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        screenReader = ScreenReader(this)
        val keyStore = SecureKeyStore(this)
        val brain = MultiProviderBrain(this, keyStore)
        val workspace = WorkspaceStore(this)
        val history = TaskHistoryStore(this)
        val github = GitHubClient(this, keyStore)
        val ui = UiActions(this)
        AccessibilityRuntime.ensureConversation(this)
        overlay = OrbitOverlay(
            service = this,
            onMicToggle = { if (::micSession.isInitialized) micSession.toggle() },
            onStop = {
                if (::taskEngine.isInitialized && !taskEngine.cancel()) {
                    AccessibilityRuntime.appendMessage(ChatRole.SYSTEM, "Çalışan bir görev yok.")
                }
            },
            onRun = {
                when {
                    !::taskEngine.isInitialized || !::micSession.isInitialized -> Unit
                    taskEngine.isPaused -> taskEngine.resume()
                    !micSession.isArmed -> AccessibilityRuntime.appendMessage(
                        ChatRole.ASSISTANT,
                        "Mikrofon kapalı. Açmak için ORBIT menüsünden \"Mikrofon Aç/Kapat\" seçeneğini kullan ya da yazılı komut yaz."
                    )
                    else -> micSession.resumeListeningIfArmed()
                }
            },
            onSteer = {
                when {
                    !::taskEngine.isInitialized || !::micSession.isInitialized -> Unit
                    taskEngine.hasPendingApproval() -> AccessibilityRuntime.appendMessage(
                        ChatRole.ASSISTANT,
                        "Onay bekleniyor. Onayla veya reddet de."
                    )
                    !micSession.isArmed -> AccessibilityRuntime.appendMessage(
                        ChatRole.ASSISTANT,
                        "Mikrofon kapalı. Açmak için ORBIT menüsünden \"Mikrofon Aç/Kapat\" seçeneğini kullan."
                    )
                    else -> micSession.resumeListeningIfArmed()
                }
            },
            onApprove = { if (::taskEngine.isInitialized) taskEngine.resolveApproval(true) },
            onDeny = { if (::taskEngine.isInitialized) taskEngine.resolveApproval(false) }
        )
        taskEngine = TaskEngine(
            context = this,
            brain = brain,
            screen = screenReader,
            ui = ui,
            workspace = workspace,
            history = history,
            github = github,
            onHud = { state -> overlay.updateHud(state) },
            onState = { state -> AccessibilityRuntime.updateTaskState(state) },
            onFlash = { bounds, label -> overlay.flashTarget(bounds, label) },
            onClearHighlight = { overlay.clearTarget() },
            onProgress = { text -> AccessibilityRuntime.streamReply(text) },
            onReply = { text -> AccessibilityRuntime.completeAssistantReply(text) },
            onPhase = { phase ->
                AccessibilityRuntime.updateTaskPhase(phase)
                overlay.setActive(
                    phase in setOf(
                        com.anon.sky.core.TaskPhase.UNDERSTANDING,
                        com.anon.sky.core.TaskPhase.PLANNING,
                        com.anon.sky.core.TaskPhase.EXECUTING,
                        com.anon.sky.core.TaskPhase.VERIFYING
                    ) || AccessibilityRuntime.microphoneState.value.isArmedForOverlay()
                )
            }
        )
        voiceController = VoiceAgentController(
            context = this,
            onListeningChanged = { listening -> if (::micSession.isInitialized) micSession.onListeningChanged(listening) },
            onPartialResult = { partial -> if (::micSession.isInitialized) micSession.onPartialResult(partial) },
            onFinalResult = { transcript, language ->
                if (::micSession.isInitialized) micSession.onFinalResult(transcript, language)
            },
            onLanguageDetected = { },
            onError = { message, code -> if (::micSession.isInitialized) micSession.onError(message, code) }
        )
        micSession = MicrophoneSession(
            context = this,
            controller = voiceController,
            scope = serviceScope,
            onCommand = { transcript, language -> handleVoiceCommand(transcript, language) },
            onPartial = { partial -> if (::taskEngine.isInitialized) taskEngine.onVoicePartial(partial) },
            onStateChanged = { state, detail ->
                overlay.setMicState(state)
                overlay.setActive(
                    (::taskEngine.isInitialized && taskEngine.isRunning) || state.isArmedForOverlay()
                )
                AccessibilityRuntime.updateMicrophoneState(state, detail)
                if (::taskEngine.isInitialized) {
                    taskEngine.onVoiceListeningChanged(state == MicrophoneState.LISTENING)
                }
                // Real failures are written into the conversation as assistant text.
                if (detail.isNotBlank() && (state == MicrophoneState.ERROR || state == MicrophoneState.INTERRUPTED)) {
                    AccessibilityRuntime.appendMessage(ChatRole.ASSISTANT, detail)
                }
            }
        )
        orbitVisible = false
        overlay.setBubbleVisible(false)
        overlay.setMicState(MicrophoneState.OFF)
        AccessibilityRuntime.updateOrbitVisible(false)
        AccessibilityRuntime.attach(this)
    }

    private fun MicrophoneState.isArmedForOverlay(): Boolean =
        this == MicrophoneState.STARTING || this == MicrophoneState.LISTENING || this == MicrophoneState.INTERRUPTED

    /** Text-only command handling. The microphone session stays exactly as the user left it. */
    private fun handleVoiceCommand(transcript: String, language: String?) {
        val clean = transcript.trim()
        if (clean.isBlank()) return
        AccessibilityRuntime.appendMessage(ChatRole.USER, clean)
        val normalized = clean.lowercase().trim('.', '!', '?', ',')
        if (taskEngine.hasPendingApproval()) {
            when {
                normalized in STOP_WORDS -> {
                    taskEngine.resolveApproval(false)
                    taskEngine.cancel()
                }
                normalized in APPROVE_WORDS -> {
                    taskEngine.resolveApproval(true)
                    AccessibilityRuntime.appendMessage(ChatRole.SYSTEM, "Onaylandı.")
                }
                normalized in DENY_WORDS -> {
                    taskEngine.resolveApproval(false)
                    AccessibilityRuntime.appendMessage(ChatRole.SYSTEM, "Reddedildi.")
                }
                else -> AccessibilityRuntime.appendMessage(ChatRole.ASSISTANT, "Onay bekleniyor. Onayla veya reddet de.")
            }
            return
        }
        val running = taskEngine.isRunning
        val paused = taskEngine.isPaused
        when {
            normalized in STOP_WORDS -> {
                if (!taskEngine.cancel() && !running) {
                    AccessibilityRuntime.appendMessage(ChatRole.ASSISTANT, "Çalışan bir görev yok.")
                }
            }
            normalized in PAUSE_WORDS -> {
                if (!taskEngine.pause()) AccessibilityRuntime.appendMessage(ChatRole.ASSISTANT, "Çalışan bir görev yok.")
            }
            normalized in RESUME_WORDS -> {
                if (!taskEngine.resume() && !paused) {
                    AccessibilityRuntime.appendMessage(ChatRole.ASSISTANT, "Devam edecek duraklatılmış bir görev yok.")
                }
            }
            else -> taskEngine.submit(clean, language)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val type = event?.eventType ?: return
        // Ignore our own overlay windows so HUD updates are not counted as screen changes.
        if (event.packageName?.toString() == packageName) return
        when (type) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> screenReader.incrementEvents()
            else -> Unit
        }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::overlay.isInitialized) runCatching { overlay.onConfigurationChanged() }
    }

    /** Called when the user turns the accessibility service off or the system unbinds it. */
    override fun onUnbind(intent: Intent?): Boolean {
        cleanupComponents()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanupComponents()
        super.onDestroy()
    }

    /** Safe on destroy and when Android re-delivers onServiceConnected(). */
    private fun cleanupComponents() {
        orbitVisible = false
        AccessibilityRuntime.updateOrbitVisible(false)
        if (::micSession.isInitialized) runCatching { micSession.shutdown() }
        if (::taskEngine.isInitialized) runCatching { taskEngine.shutdown() }
        if (::overlay.isInitialized) runCatching { overlay.destroy() }
        if (::voiceController.isInitialized) runCatching { voiceController.destroy() }
        runCatching { serviceScope.cancel() }
        AccessibilityRuntime.detach(this)
    }

    // ------------------------------------------------------------------
    // Bridge used by AccessibilityRuntime (app UI)
    // ------------------------------------------------------------------

    fun isOrbitVisible(): Boolean = orbitVisible && (!::overlay.isInitialized || overlay.isBubbleVisible)

    /**
     * Adds or removes the real floating bubble. Returns true only when the bubble is
     * now in the requested state, so the home screen never shows ACTIVE on failure.
     */
    fun setOrbitVisible(visible: Boolean): Boolean {
        val ok = try {
            if (visible) {
                orbitVisible = overlay.setBubbleVisible(true) && overlay.isBubbleVisible
            } else {
                overlay.setBubbleVisible(false)
                orbitVisible = false
            }
            orbitVisible == visible
        } catch (error: Exception) {
            orbitVisible = if (::overlay.isInitialized) runCatching { overlay.isBubbleVisible }.getOrDefault(false) else false
            false
        }
        AccessibilityRuntime.updateOrbitVisible(orbitVisible)
        return ok
    }

    /** Real reason the bubble window could not be added (e.g. BadTokenException). */
    fun orbitErrorMessage(): String? =
        if (::overlay.isInitialized) overlay.lastError else null

    /** Keeps the home screen's ORBIT state in sync with the real window attachment. */
    fun syncOrbitState() {
        if (!::overlay.isInitialized) return
        val attached = runCatching { overlay.isBubbleVisible }.getOrDefault(false)
        if (orbitVisible != attached) {
            orbitVisible = attached
            AccessibilityRuntime.updateOrbitVisible(attached)
        }
    }

    fun resolveApproval(approved: Boolean): Boolean = taskEngine.resolveApproval(approved)

    fun setOverlayOpacity(percent: Int): Boolean = runCatching {
        overlay.applyOpacity(percent)
        true
    }.getOrDefault(false)

    /** User turns the persistent microphone session on or off (home screen button). */
    fun setMicrophoneEnabled(enabled: Boolean): Boolean {
        if (!::micSession.isInitialized) return false
        return if (enabled) {
            micSession.turnOn()
        } else {
            micSession.turnOff()
            true
        }
    }

    internal fun flashTarget(bounds: Rect, label: String) {
        overlay.flashTarget(bounds, label)
    }

    internal fun submitVoiceTask(transcript: String, language: String?): Boolean =
        taskEngine.submit(transcript, language)

    internal fun cancelActiveTask(): Boolean = taskEngine.cancel()

    internal fun pauseActiveTask(): Boolean = taskEngine.pause()

    internal fun resumePausedTask(): Boolean = taskEngine.resume()

    internal fun inspectWindow(): String = screenReader.snapshot().toPrompt()

    private companion object {
        val STOP_WORDS = setOf("dur", "durdur", "stop", "iptal", "cancel", "kes")
        val PAUSE_WORDS = setOf("duraklat", "bekle", "pause", "mola")
        val RESUME_WORDS = setOf("devam", "devam et", "continue", "resume", "kaldığın yerden devam et")
        val APPROVE_WORDS = setOf("onayla", "onay", "onaylıyorum", "evet", "kabul", "approve", "yes", "confirm")
        val DENY_WORDS = setOf("reddet", "red", "hayır", "hayir", "vazgeç", "vazgec", "deny", "no", "iptal et")
    }
}
