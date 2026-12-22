package com.anon.sky.agent

enum class AgentAction {
    OPEN_APP,
    INSPECT_SCREEN,
    TAP,
    TYPE_TEXT,
    SCROLL,
    WAIT,
    NONE
}

enum class AgentRisk {
    LOW,
    MEDIUM,
    HIGH
}

data class AgentStep(
    val action: AgentAction,
    val description: String,
    val target: String,
    val value: String,
    val risk: AgentRisk,
    val requiresConfirmation: Boolean = true
)

data class AgentPlan(
    val reply: String,
    val language: String,
    val intent: String,
    val steps: List<AgentStep>
)

sealed interface AgentBrainResult {
    data class Success(val plan: AgentPlan) : AgentBrainResult
    data object NotConfigured : AgentBrainResult
    data class Failure(val message: String) : AgentBrainResult
}
