package com.anon.sky.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.anon.sky.core.MicrophoneState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Persistent microphone session, completely separate from the task engine.
 *
 * While the user keeps the session ON ("armed") the controller listens continuously:
 * after each final result (a command was delivered) or a normal silence timeout it listens
 * again on its own. Task success, task failure, Stop and Run never change the session state.
 * The session turns OFF only when the user switches it OFF, when the permission is revoked
 * (ERROR), or when listening cannot be recovered (INTERRUPTED, resumable with Run).
 */
class MicrophoneSession(
    context: Context,
    private val controller: VoiceAgentController,
    private val scope: CoroutineScope,
    private val onCommand: (String, String?) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onStateChanged: (MicrophoneState, String) -> Unit
) {
    private val appContext = context.applicationContext
    private var armed = false
    private var state = MicrophoneState.OFF
    private var restartJob: Job? = null
    private var consecutiveErrors = 0
    private var lastError = ""

        val isArmed: Boolean get() = armed
    val currentState: MicrophoneState get() = state 

    fun toggle() {
        if (armed) turnOff() else turnOn()
    }

    /** User explicitly turns the microphone session ON. Returns true when the session is armed. */
    fun turnOn(): Boolean {
        if (armed && (state == MicrophoneState.LISTENING || state == MicrophoneState.STARTING)) return true
        if (!hasPermission()) {
            armed = false
            publish(MicrophoneState.ERROR, "Mikrofon izni yok. ANON SKY → Sistem İzinleri bölümünden mikrofon iznini ver.")
            return false
        }
        if (!controller.isAvailable) {
            armed = false
            publish(MicrophoneState.ERROR, "Bu cihazda konuşma tanıma servisi yok. Yazılı komut kullanabilirsin.")
            return false
        }
        armed = true
        consecutiveErrors = 0
        lastError = ""
        startNow()
        return true
    }

    /** User explicitly turns the microphone session OFF. */
    fun turnOff() {
        armed = false
        restartJob?.cancel()
        restartJob = null
        consecutiveErrors = 0
        runCatching { controller.cancelListening() }
        publish(MicrophoneState.OFF, "")
    }

    /**
     * Run button: resumes listening for an armed session (for example after INTERRUPTED)
     * without touching the task. Returns false when the session is OFF.
     */
    fun resumeListeningIfArmed(): Boolean {
        if (!armed) return false
        if (state == MicrophoneState.LISTENING || state == MicrophoneState.STARTING) return true
        if (!hasPermission()) {
            armed = false
            publish(MicrophoneState.ERROR, "Mikrofon izni kaldırıldı. Sistem İzinleri bölümünden yeniden ver.")
            return false
        }
        consecutiveErrors = 0
        lastError = ""
        startNow()
        return true
    }

    /** True when the last failure was a real error (not just silence) worth showing to the user. */
    fun consumeLastError(): String? {
        val value = lastError
        lastError = ""
        return value
    }

    /** Service teardown only. */
    fun shutdown() {
        armed = false
        restartJob?.cancel()
        restartJob = null
        consecutiveErrors = 0
        publish(MicrophoneState.OFF, "")
    }

    // ------------------------------------------------------------------
    // Callbacks from VoiceAgentController (main thread)
    // ------------------------------------------------------------------

    fun onListeningChanged(listening: Boolean) {
        if (!armed) return
        if (listening) {
            consecutiveErrors = 0
            publish(MicrophoneState.LISTENING, "")
        }
        // When false the utterance ended or was cancelled; onFinalResult/onError follows and decides the next step.
    }

    fun onPartialResult(partial: String) {
        if (armed) onPartial(partial)
    }

    fun onFinalResult(text: String, language: String?) {
        if (!armed) return
        consecutiveErrors = 0
        publish(MicrophoneState.LISTENING, "")
        onCommand(text, language)
        // The command was delivered; the task may run, finish or fail. The microphone stays ON.
        if (armed) scheduleRestart(RESTART_AFTER_RESULT_MS)
    }

    fun onError(message: String, code: Int) {
        if (!armed) return
        when (code) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                armed = false
                restartJob?.cancel()
                restartJob = null
                publish(MicrophoneState.ERROR, "Mikrofon izni kaldırıldı. Sistem İzinleri bölümünden yeniden ver.")
            }
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                // Normal silence while the session is ON: listen again without reporting an error.
                consecutiveErrors = 0
                scheduleRestart(RESTART_AFTER_SILENCE_MS)
            }
            else -> {
                consecutiveErrors += 1
                lastError = message
                val audioProblem = code == SpeechRecognizer.ERROR_AUDIO
                if (consecutiveErrors >= MAX_CONSECUTIVE_ERRORS) {
                    // Stop retrying in a loop and show the real state. Run resumes the session.
                    restartJob?.cancel()
                    restartJob = null
                    publish(MicrophoneState.INTERRUPTED, "$message Çalıştır'a basarak yeniden dene.")
                } else {
                    // Transient failure: state shows INTERRUPTED while the session retries on its own.
                    publish(MicrophoneState.INTERRUPTED, "")
                    scheduleRestart(if (audioProblem || code == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) RETRY_AFTER_BLOCK_MS else RESTART_AFTER_ERROR_MS)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startNow() {
        restartJob?.cancel()
        restartJob = null
        if (!armed) return
        publish(MicrophoneState.STARTING, "")
        controller.startListening()
    }

    private fun scheduleRestart(delayMs: Long) {
        restartJob?.cancel()
        if (!armed) return
        restartJob = scope.launch {
            delay(delayMs)
            if (armed) startNow()
        }
    }

    private fun publish(newState: MicrophoneState, detail: String) {
        state = newState
        onStateChanged(newState, detail)
    }

    private companion object {
        const val MAX_CONSECUTIVE_ERRORS = 4
        const val RESTART_AFTER_RESULT_MS = 250L
        const val RESTART_AFTER_SILENCE_MS = 150L
        const val RESTART_AFTER_ERROR_MS = 700L
        const val RETRY_AFTER_BLOCK_MS = 1600L
    }
}
