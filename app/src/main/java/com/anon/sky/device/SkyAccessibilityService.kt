package com.anon.sky.device

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import com.anon.sky.ai.GitHubClient
import com.anon.sky.ai.MultiProviderBrain
import com.anon.sky.ai.SecureKeyStore
import com.anon.sky.core.TaskHistoryStore
import com.anon.sky.files.WorkspaceStore
import com.anon.sky.voice.VoiceAgentController
import com.anon.sky.voice.VoiceResponseEngine

/**
 * Thin accessibility service: wires the screen reader, task engine, overlay and
 * voice controllers together. It reads UI only while a task runs or the user
 * asks for an inspection. The floating ORBIT bubble starts hidden and is
 * toggled by the ORBIT CORE button on the home screen.
 */
class SkyAccessibilityService : AccessibilityService() {
    private lateinit var screenReader: ScreenReader
    private lateinit var taskEngine: TaskEngine
    private lateinit var overlay: OrbitOverlay
    private lateinit var voiceController: VoiceAgentController
    private lateinit var voiceResponseEngine: VoiceResponseEngine
    private var microphoneArmed = false
    private var orbitVisible = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        cleanupComponents()
        screenReader = ScreenReader(this)
        val keyStore = SecureKeyStore(this)
        val brain = MultiProviderBrain(this, keyStore)
        val workspace = WorkspaceStore(this)
        val history = TaskHistoryStore(this)
        val github = GitHubClient(this, keyStore)
        val ui = UiActions(this)
        voiceResponseEngine = VoiceResponseEngine(this)
        overlay = OrbitOverlay(
            service = this,
            onMicToggle = {
                microphoneArmed = !microphoneArmed
                overlay.setMicEnabled(microphoneArmed)
                if (!microphoneArmed) voiceController.cancelListening()
            },
            onStop = {
                taskEngine.cancel()
                voiceController.cancelListening()
                voiceResponseEngine.stop()
            },
            onRun = {
                when {
                    taskEngine.isPaused -> taskEngine.resume()
                    !microphoneArmed -> voiceResponseEngine.speak("Önce mikrofonu aç.", null)
                    else -> startVoiceCapture()
                }
            },
            onSteer = {
                when {
                    taskEngine.hasPendingApproval() -> voiceResponseEngine.speak("Onay bekleniyor. Onayla veya reddet de.", null)
                    !microphoneArmed -> voiceResponseEngine.speak("Önce mikrofonu aç.", null)
                    else -> startVoiceCapture()
                }
            },
            onApprove = { taskEngine.resolveApproval(true) },
            onDeny = { taskEngine.resolveApproval(false) }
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
            speak = { text, lang -> voiceResponseEngine.speak(text, lang) }
        )
        voiceController = VoiceAgentController(
            context = this,
            onListeningChanged = { listening -> taskEngine.onVoiceListeningChanged(listening) },
            onPartialResult = { partial -> taskEngine.onVoicePartial(partial) },
            onFinalResult = { transcript, language ->
                taskEngine.onVoiceListeningChanged(false)
                handleVoiceCommand(transcript, language)
            },
            onLanguageDetected = { },
            onError = { message ->
                taskEngine.onVoiceListeningChanged(false)
                voiceResponseEngine.speak(message, null)
            }
        )
        orbitVisible = false
        overlay.setBubbleVisible(false)
        AccessibilityRuntime.updateOrbitVisible(false)
        AccessibilityRuntime.attach(this)
    }

    private fun startVoiceCapture() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            voiceResponseEngine.speak("Mikrofon izni için ANON SKY uygulamasını açıp izin vermelisin.", null)
            return
        }
        voiceController.startListening()
    }

    private fun handleVoiceCommand(transcript: String, language: String?) {
        val normalized = transcript.trim().lowercase().trim('.', '!', '?', ',')
        if (taskEngine.hasPendingApproval()) {
            when {
                normalized in STOP_WORDS -> {
                    taskEngine.resolveApproval(false)
                    taskEngine.cancel()
                    voiceResponseEngine.stop()
                    voiceResponseEngine.speak("Görev durduruldu.", language)
                }
                normalized in APPROVE_WORDS -> {
                    taskEngine.resolveApproval(true)
                    voiceResponseEngine.speak("Onaylandı.", language)
                }
                normalized in DENY_WORDS -> {
                    taskEngine.resolveApproval(false)
                    voiceResponseEngine.speak("Reddedildi.", language)
                }
                else -> voiceResponseEngine.speak("Onay bekleniyor. Onayla veya reddet de.", language)
            }
            return
        }
        val running = taskEngine.isRunning
        val paused = taskEngine.isPaused
        when {
            normalized in STOP_WORDS -> {
                if (running) {
                    taskEngine.cancel()
                    voiceResponseEngine.stop()
                    voiceResponseEngine.speak("Görev durduruldu.", language)
                } else {
                    voiceResponseEngine.speak("Çalışan bir görev yok.", language)
                }
            }
            normalized in PAUSE_WORDS -> {
                if (running) taskEngine.pause() else voiceResponseEngine.speak("Çalışan bir görev yok.", language)
            }
            normalized in RESUME_WORDS -> {
                if (paused) taskEngine.resume() else voiceResponseEngine.speak("Devam edecek duraklatılmış bir görev yok.", language)
            }
            else -> taskEngine.submit(transcript, language)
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
        if (::taskEngine.isInitialized) runCatching { taskEngine.shutdown() }
        if (::overlay.isInitialized) runCatching { overlay.destroy() }
        if (::voiceController.isInitialized) runCatching { voiceController.destroy() }
        if (::voiceResponseEngine.isInitialized) runCatching { voiceResponseEngine.shutdown() }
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
                if (::voiceController.isInitialized) runCatching { voiceController.cancelListening() }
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

    fun testSpeak(): Boolean = runCatching {
        voiceResponseEngine.speak("Merhaba, ben ANON SKY. Sesli yanıt sistemi hazır.", null)
        true
    }.getOrDefault(false)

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
