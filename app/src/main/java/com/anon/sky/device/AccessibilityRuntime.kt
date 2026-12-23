package com.anon.sky.device

import android.content.Context
import com.anon.sky.core.ChatMessage
import com.anon.sky.core.ChatRole
import com.anon.sky.core.ConversationStore
import com.anon.sky.core.LiveTaskState
import com.anon.sky.core.MicrophoneState
import com.anon.sky.core.TaskPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Bridge between the Compose UI and the running accessibility service.
 * The UI only reads real service state and sends high-level commands.
 */
object AccessibilityRuntime {
    @Volatile private var activeService: SkyAccessibilityService? = null
    @Volatile private var conversationStore: ConversationStore? = null

    private val _taskState = MutableStateFlow<LiveTaskState?>(null)
    val taskState: StateFlow<LiveTaskState?> = _taskState
    private val _taskPhase = MutableStateFlow(TaskPhase.IDLE)
    val taskPhase: StateFlow<TaskPhase> = _taskPhase
    private val _orbitVisible = MutableStateFlow(false)
    val orbitVisible: StateFlow<Boolean> = _orbitVisible

    // Persistent microphone session state (independent from the task state).
    private val _microphoneState = MutableStateFlow(MicrophoneState.OFF)
    val microphoneState: StateFlow<MicrophoneState> = _microphoneState
    private val _microphoneDetail = MutableStateFlow("")
    val microphoneDetail: StateFlow<String> = _microphoneDetail

    // On-device conversation shown in the chat interface.
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages
    private val _streamingReply = MutableStateFlow<String?>(null)
    val streamingReply: StateFlow<String?> = _streamingReply

    val isConnected: Boolean get() = activeService != null
    val isVisionActive: Boolean get() = ScreenFrameProvider.isActive

    internal fun attach(service: SkyAccessibilityService) {
        activeService = service
        _orbitVisible.value = service.isOrbitVisible()
        _microphoneState.value = MicrophoneState.OFF
        _microphoneDetail.value = ""
        _streamingReply.value = null
    }

    internal fun detach(service: SkyAccessibilityService) {
        if (activeService === service) {
            activeService = null
            _taskState.value = null
            _orbitVisible.value = false
            _microphoneState.value = MicrophoneState.OFF
            _microphoneDetail.value = ""
            _streamingReply.value = null
        }
    }

    internal fun updateTaskState(state: LiveTaskState?) {
        _taskState.value = state
    }

    internal fun updateTaskPhase(phase: TaskPhase) {
        _taskPhase.value = phase
    }

    internal fun updateOrbitVisible(visible: Boolean) {
        _orbitVisible.value = visible
    }

    internal fun updateMicrophoneState(state: MicrophoneState, detail: String) {
        _microphoneState.value = state
        _microphoneDetail.value = detail
    }

    // ------------------------------------------------------------------
    // Conversation (local, on-device)
    // ------------------------------------------------------------------

    /** Loads the stored conversation once. Safe to call from every screen and the service. */
    @Synchronized
    fun ensureConversation(context: Context) {
        if (conversationStore == null) {
            val store = ConversationStore(context.applicationContext)
            conversationStore = store
            _messages.value = store.readAll()
        }
    }

    /** Appends a message to the local conversation and notifies the UI. */
    fun appendMessage(role: ChatRole, text: String): ChatMessage? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val store = conversationStore ?: return null
        val message = store.append(role, clean)
        _messages.value = store.readAll()
        if (role != ChatRole.USER) _streamingReply.value = null
        return message
    }

    /** Live status text of the running task, shown as a streaming assistant bubble. */
    internal fun streamReply(text: String?) {
        _streamingReply.value = text?.trim()?.takeIf { it.isNotEmpty() }?.take(600)
    }

    /** Final assistant answer: stored in the conversation and replaces the streaming bubble. */
    internal fun completeAssistantReply(text: String) {
        _streamingReply.value = null
        appendMessage(ChatRole.ASSISTANT, text)
    }

    fun clearConversation() {
        conversationStore?.clear()
        _messages.value = emptyList()
        _streamingReply.value = null
    }

    // ------------------------------------------------------------------
    // Commands to the accessibility service
    // ------------------------------------------------------------------

    /** Adds or removes the real floating ORBIT bubble. True only if the window is in the requested state. */
    fun setOrbitVisible(visible: Boolean): Boolean =
        activeService?.setOrbitVisible(visible) ?: false

    /** Re-reads the real overlay window state into [orbitVisible]. */
    fun syncOrbitState() {
        activeService?.syncOrbitState()
    }

    /** Why the last bubble add failed (e.g. BadTokenException); null when it worked. */
    fun orbitFailureReason(): String? = activeService?.orbitErrorMessage()

    /** User toggles the persistent microphone session through the home screen. */
    fun setMicrophoneEnabled(enabled: Boolean): Boolean =
        activeService?.setMicrophoneEnabled(enabled) ?: false

    fun submitVoiceTask(transcript: String, language: String?): Boolean =
        activeService?.submitVoiceTask(transcript, language) ?: false

    fun cancelTask(): Boolean = activeService?.cancelActiveTask() ?: false

    fun pauseTask(): Boolean = activeService?.pauseActiveTask() ?: false

    fun resumeTask(): Boolean = activeService?.resumePausedTask() ?: false

    fun resolveApproval(approved: Boolean): Boolean = activeService?.resolveApproval(approved) ?: false

    fun setOverlayOpacity(percent: Int): Boolean = activeService?.setOverlayOpacity(percent) ?: false

    fun inspectActiveWindow(): String = activeService?.inspectWindow()
        ?: "ANON SKY erişilebilirlik servisi bağlı değil. Sistem İzinleri ekranından servisi etkinleştir."
}
