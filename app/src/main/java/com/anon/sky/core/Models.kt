package com.anon.sky.core

/** Every action the autonomous engine can execute. One model response carries one action. */
enum class AgentAction {
    // UI / device control
    OPEN_APP,
    CLOSE_APP,
    TAP,
    LONG_PRESS,
    DOUBLE_TAP,
    DRAG,
    SWIPE,
    SCROLL,
    TYPE_TEXT,
    TYPE_ARTIFACT,
    CLEAR_TEXT,
    COPY_TEXT,
    PASTE_TEXT,
    BACK,
    HOME,
    RECENTS,
    OPEN_URL,
    OPEN_SETTINGS,
    RUN_COMMAND,
    WAIT,
    INSPECT_SCREEN,

    // Workspace file engine (SAF)
    LIST_FILES,
    READ_FILE,
    WRITE_FILE,
    RESTORE_FILE,
    CREATE_FOLDER,
    RENAME_PATH,
    DELETE_PATH,
    COPY_PATH,
    MOVE_PATH,
    EXTRACT_ZIP,
    OPEN_PREVIEW,

    // GitHub
    GITHUB_REPOS,
    GITHUB_READ,
    GITHUB_PUSH,
    GITHUB_BRANCH,
    GITHUB_PR,
    GITHUB_ACTIONS,

    NONE
}

enum class AgentRisk { LOW, MEDIUM, HIGH }

data class AgentStep(
    val action: AgentAction,
    val description: String,
    val target: String,
    val value: String,
    val risk: AgentRisk
)

data class AgentPlan(
    val reply: String,
    val language: String,
    val intent: String,
    val steps: List<AgentStep>
)

sealed interface BrainResult {
    data class Success(val plan: AgentPlan) : BrainResult
    data object NotConfigured : BrainResult
    data class Failure(val message: String) : BrainResult
}

data class CodeFile(
    val fileName: String,
    val language: String,
    val explanation: String,
    val code: String
)

data class CodeProject(
    val summary: String,
    val files: List<CodeFile>
)

/** Result of one executed action. */
data class ActionResult(
    val ok: Boolean,
    val message: String,
    val fatal: Boolean = false,
    val uiChanged: Boolean = false
)

/** Live state of the autonomous engine, consumed by the app UI and the overlay HUD. */
data class LiveTaskState(
    val running: Boolean,
    val paused: Boolean,
    val task: String,
    val step: Int,
    val maxSteps: Int,
    val headline: String,
    val detail: String = "",
    val recent: String = "",
    val listening: Boolean = false,
    val transcript: String = ""
)
