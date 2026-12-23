package com.anon.sky.core

/**
 * Explicit state models from the V3 specification.
 * Task state and microphone state live in separate components and never drive each other:
 * a task reaching COMPLETED, FAILED or CANCELLED never changes the microphone state.
 */
enum class TaskPhase {
    IDLE,
    UNDERSTANDING,
    PLANNING,
    EXECUTING,
    VERIFYING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

enum class MicrophoneState {
    OFF,
    REQUESTING_PERMISSION,
    STARTING,
    LISTENING,
    INTERRUPTED,
    ERROR
}

/** True while the user has the microphone session switched ON (armed). */
val MicrophoneState.isArmed: Boolean
    get() = this == MicrophoneState.STARTING || this == MicrophoneState.LISTENING || this == MicrophoneState.INTERRUPTED

fun MicrophoneState.label(): String = when (this) {
    MicrophoneState.OFF -> "Kapalı"
    MicrophoneState.REQUESTING_PERMISSION -> "İzin bekleniyor"
    MicrophoneState.STARTING -> "Başlatılıyor"
    MicrophoneState.LISTENING -> "Dinliyor"
    MicrophoneState.INTERRUPTED -> "Kesildi"
    MicrophoneState.ERROR -> "Hata"
}

enum class ChatRole { USER, ASSISTANT, SYSTEM }

/** One message of the on-device conversation. */
data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val text: String,
    val timeMs: Long
)
