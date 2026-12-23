package com.anon.sky.device

import com.anon.sky.core.LiveTaskState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Bridge between the Compose UI and the running accessibility service.
 * The UI only reads real service state and sends high-level commands.
 */
object AccessibilityRuntime {
    @Volatile private var activeService: SkyAccessibilityService? = null
    private val _taskState = MutableStateFlow<LiveTaskState?>(null)
    val taskState: StateFlow<LiveTaskState?> = _taskState
    private val _orbitVisible = MutableStateFlow(false)
    val orbitVisible: StateFlow<Boolean> = _orbitVisible

    val isConnected: Boolean get() = activeService != null
    val isVisionActive: Boolean get() = ScreenFrameProvider.isActive

    internal fun attach(service: SkyAccessibilityService) {
        activeService = service
        _orbitVisible.value = service.isOrbitVisible()
    }

    internal fun detach(service: SkyAccessibilityService) {
        if (activeService === service) {
            activeService = null
            _taskState.value = null
            _orbitVisible.value = false
        }
    }

    internal fun updateTaskState(state: LiveTaskState?) {
        _taskState.value = state
    }

    internal fun updateOrbitVisible(visible: Boolean) {
        _orbitVisible.value = visible
    }

    /** Adds or removes the real floating ORBIT bubble. True only if the window is in the requested state. */
    fun setOrbitVisible(visible: Boolean): Boolean =
        activeService?.setOrbitVisible(visible) ?: false

    /** Re-reads the real overlay window state into [orbitVisible]. */
    fun syncOrbitState() {
        activeService?.syncOrbitState()
    }

    /** Why the last bubble add failed (e.g. BadTokenException); null when it worked. */
    fun orbitFailureReason(): String? = activeService?.orbitErrorMessage()

    fun submitVoiceTask(transcript: String, language: String?): Boolean =
        activeService?.submitVoiceTask(transcript, language) ?: false

    fun cancelTask(): Boolean = activeService?.cancelActiveTask() ?: false

    fun pauseTask(): Boolean = activeService?.pauseActiveTask() ?: false

    fun resumeTask(): Boolean = activeService?.resumePausedTask() ?: false

    fun resolveApproval(approved: Boolean): Boolean = activeService?.resolveApproval(approved) ?: false

    fun setOverlayOpacity(percent: Int): Boolean = activeService?.setOverlayOpacity(percent) ?: false

    fun testSpeak(): Boolean = activeService?.testSpeak() ?: false

    fun inspectActiveWindow(): String = activeService?.inspectWindow()
        ?: "ANON SKY erişilebilirlik servisi bağlı değil. Sistem İzinleri ekranından servisi etkinleştir."
}
