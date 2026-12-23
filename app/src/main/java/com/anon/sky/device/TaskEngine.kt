package com.anon.sky.device

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import com.anon.sky.ai.GitHubClient
import com.anon.sky.ai.MultiProviderBrain
import com.anon.sky.core.ActionResult
import com.anon.sky.core.AgentAction
import com.anon.sky.core.AgentSafetyPolicy
import com.anon.sky.core.AgentStep
import com.anon.sky.core.BrainResult
import com.anon.sky.core.LiveTaskState
import com.anon.sky.core.TaskHistoryStore
import com.anon.sky.core.TaskPhase
import com.anon.sky.files.LocalPreviewServer
import com.anon.sky.files.WorkspaceStore
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Autonomous observe -> plan one action -> execute -> verify loop.
 * Handles live voice steering, pause/resume/checkpoints, on-screen approval for
 * high-impact steps, coding artifacts, workspace files, root shell and GitHub.
 */
class TaskEngine(
    private val context: Context,
    private val brain: MultiProviderBrain,
    private val screen: ScreenReader,
    private val ui: UiActions,
    private val workspace: WorkspaceStore,
    private val history: TaskHistoryStore,
    private val github: GitHubClient,
    private val onHud: (OrbitHudState?) -> Unit,
    private val onState: (LiveTaskState?) -> Unit,
    private val onFlash: (Rect, String) -> Unit,
    private val onClearHighlight: () -> Unit,
    /** Live natural-language status of the running task (streaming bubble). */
    private val onProgress: (String?) -> Unit,
    /** Final written reply of a finished task (text only; the app never speaks). */
    private val onReply: (String) -> Unit,
    /** Explicit task state changes. Independent from the microphone session. */
    private val onPhase: (TaskPhase) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs = context.applicationContext
        .getSharedPreferences("anon_sky_paused_task", Context.MODE_PRIVATE)

    private var job: Job? = null
    private var sequence = 0
    @Volatile private var running = false
    private var currentTask = ""
    private var currentLanguage: String? = null
    private var currentLiveMode = false
    private var currentHistory: List<String> = emptyList()
    private var currentArtifacts: Map<String, String> = emptyMap()
    private var completedTurns = 0

    private var phase = TaskPhase.IDLE
    private fun setPhase(value: TaskPhase) {
        phase = value
        onPhase(value)
    }

    private var hudStep = 0
    private var hudHeadline = ""
    private var hudDetail = ""
    private var hudRecent = ""
    private var hudTask = ""
    private var hudListening = false
    private var hudTranscript = ""
    private var hudApproval: String? = null
    private var approvalContinuation: CancellableContinuation<Boolean>? = null

    init {
        // A checkpoint left by a killed process becomes a resumable paused task.
        restorePausedUi()
    }

    val isRunning: Boolean get() = running
    val isPaused: Boolean get() = !running && !prefs.getString("task", null).isNullOrBlank()
    fun hasPendingApproval(): Boolean = approvalContinuation?.isActive == true

    /**
     * Starts a new task. If another task runs, the new utterance redirects it (live voice steering);
     * the new command is accepted and interpreted, never silently discarded.
     */
    fun submit(transcript: String, language: String?): Boolean {
        val text = transcript.trim()
        if (text.isBlank()) return false
        val wasRunning = running
        val previousTask = if (wasRunning) currentTask else ""
        val previousHistory = if (wasRunning) currentHistory.takeLast(8) else emptyList()
        val previousArtifacts = if (wasRunning) currentArtifacts else emptyMap()
        if (wasRunning) onReply("Tamam, yönü değiştiriyorum.")
        startTask(
            text, language, previousTask, previousHistory,
            isRedirect = wasRunning, restoredArtifacts = previousArtifacts
        )
        return true
    }

    fun cancel(): Boolean {
        val wasRunning = running
        val wasPaused = !wasRunning && isPaused
        if (!wasRunning && !wasPaused) return false
        val pausedTask = prefs.getString("task", "").orEmpty()
        clearApproval()
        sequence += 1
        job?.cancel()
        job = null
        running = false
        clearPaused()
        resetHud()
        onProgress(null)
        onHud(null)
        onState(null)
        onClearHighlight()
        setPhase(TaskPhase.CANCELLED)
        if (wasRunning) {
            history.append("Görev kullanıcı tarafından durduruldu.")
            onReply("Görev durduruldu.")
        } else if (wasPaused) {
            history.append("Duraklatılan görev iptal edildi: " + pausedTask.take(160))
            onReply("Duraklatılan görev iptal edildi.")
        }
        return true
    }

    fun pause(): Boolean {
        if (!running) return false
        clearApproval()
        sequence += 1
        job?.cancel()
        job = null
        running = false
        savePaused()
        onProgress(null)
        onHud(null)
        onClearHighlight()
        setPhase(TaskPhase.PAUSED)
        onState(
            LiveTaskState(
                running = false,
                paused = true,
                task = currentTask.take(300),
                step = completedTurns,
                maxSteps = MAX_TURNS,
                headline = "Duraklatıldı",
                detail = "Kaldığın yerden devam edebilirsin",
                recent = hudRecent.take(300)
            )
        )
        history.append("Görev duraklatıldı: " + currentTask.take(200))
        onReply("Görev duraklatıldı. Devam etmek için \"devam et\" de.")
        return true
    }

    fun resume(): Boolean {
        if (running) return false
        val task = prefs.getString("task", null)?.takeIf { it.isNotBlank() } ?: return false
        val language = prefs.getString("language", null)
        val previousHistory = parseHistory(prefs.getString("history", null))
        val restoredArtifacts = parseArtifacts(prefs.getString("artifacts", null))
        val savedStep = prefs.getInt("step", 0).coerceIn(0, MAX_TURNS - 1)
        history.append("Görev devam ettirildi: " + task.take(200))
        startTask(
            task, language, "", previousHistory,
            isRedirect = false, resumed = true, restoredArtifacts = restoredArtifacts, startTurn = savedStep
        )
        return true
    }

    /** Approves or denies the pending high-impact step (overlay buttons or voice). */
    fun resolveApproval(approved: Boolean): Boolean {
        val continuation = approvalContinuation ?: return false
        approvalContinuation = null
        hudApproval = null
        if (continuation.isActive) continuation.resume(approved)
        return true
    }

    fun onVoiceListeningChanged(listening: Boolean) {
        if (!running) return
        hudListening = listening
        if (!listening) hudTranscript = ""
        publishHud()
    }

    fun onVoicePartial(partial: String) {
        if (!running) return
        hudListening = true
        hudTranscript = partial.take(160)
        publishHud()
    }

    fun shutdown() {
        clearApproval()
        sequence += 1
        job?.cancel()
        job = null
        running = false
        resetHud()
        onProgress(null)
        onHud(null)
        onClearHighlight()
        scope.cancel()
    }

    // ------------------------------------------------------------------
    // Task lifecycle
    // ------------------------------------------------------------------

    private fun startTask(
        transcript: String,
        language: String?,
        previousTask: String = "",
        previousHistory: List<String> = emptyList(),
        isRedirect: Boolean = false,
        resumed: Boolean = false,
        restoredArtifacts: Map<String, String> = emptyMap(),
        startTurn: Int = 0
    ) {
        val myId = ++sequence
        clearApproval()
        job?.cancel()
        clearPaused()
        running = true
        setPhase(TaskPhase.UNDERSTANDING)
        currentTask = transcript
        currentLanguage = language
        currentLiveMode = detectLiveMode(transcript)
        currentHistory = emptyList()
        currentArtifacts = restoredArtifacts
        completedTurns = startTurn
        hudTask = transcript.take(300)
        hudStep = startTurn + 1
        hudRecent = ""
        hudListening = false
        hudTranscript = ""
        hudHeadline = when {
            resumed -> "Göreve devam ediliyor…"
            isRedirect -> "Görev yönlendirildi, yeni komut uygulanıyor…"
            currentLiveMode -> "Canlı mod: gerçek uygulamalarla görünür çalışıyorum…"
            else -> "Hazırlanıyor…"
        }
        hudDetail = if (workspace.isConnected()) {
            "Depolama: " + workspace.storageSummary().take(160)
        } else {
            "Depolama erişimi yok · Sistem İzinleri veya Bağlantılar"
        }
        publishHud()
        saveCheckpoint(startTurn)
        job = scope.launch {
            try {
                runTask(
                    transcript, language, previousTask, previousHistory,
                    isRedirect, resumed, restoredArtifacts, startTurn
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (sequence == myId) {
                    val message = "Görev beklenmeyen bir hatayla durdu: " + (error.message ?: "bilinmeyen hata").take(140)
                    setPhase(TaskPhase.FAILED)
                    onReply(message)
                    history.append(message)
                }
            } finally {
                if (sequence == myId) {
                    job = null
                    clearApproval()
                    onProgress(null)
                    if (running) {
                        running = false
                        clearPaused()
                        resetHud()
                        onHud(null)
                        onState(null)
                        onClearHighlight()
                    }
                }
            }
        }
    }

    private suspend fun runTask(
        transcript: String,
        language: String?,
        previousTask: String,
        previousHistory: List<String>,
        isRedirect: Boolean,
        resumed: Boolean,
        restoredArtifacts: Map<String, String>,
        startTurn: Int
    ) {
        history.append(
            when {
                resumed -> "Görev devam ettirildi: "
                isRedirect -> "Görev yönlendirildi: "
                else -> "Görev başlatıldı: "
            } + transcript.take(300)
        )
        val actionHistory = mutableListOf<String>()
        if (currentLiveMode) {
            actionHistory += "ÇALIŞMA DÖNGÜSÜ: GÖZLE → ANLA → PLANLA → UYGULA → DOĞRULA. CANLI MOD AÇIK: kullanıcı işlemleri gerçek uygulamalarda görür."
            actionHistory += "STORAGE: " + workspace.storageSummary().take(320)
        }
        if (isRedirect) {
            actionHistory += "KULLANICI GÖREVİ YÖNLENDİRDİ. Önceki görev: " + previousTask.take(240)
            actionHistory += previousHistory.takeLast(8)
        } else if (previousHistory.isNotEmpty()) {
            actionHistory += "ÖNCEKİ ADIMLAR (duraklatılan görevden devam ediliyor):"
            actionHistory += previousHistory.takeLast(10)
        }

        val codeLanguage = detectCodeLanguage(transcript)
        val reuseRestored = restoredArtifacts.isNotEmpty() && (resumed || codeLanguage == null)
        if (codeLanguage != null && !reuseRestored) {
            setPhase(TaskPhase.PLANNING)
            setHud(
                headline = if (currentLiveMode) "Canlı mod: kaynak kod hazırlanıyor…" else "Kaynak kod hazırlanıyor…",
                detail = if (currentLiveMode) "Hazırlanan kod birazdan gerçek editörde görünür şekilde yazılacak" else "Bu işlem birkaç saniye sürebilir",
                step = startTurn + 1
            )
            val existing = gatherExistingWorkspaceFiles()
            val project = try {
                brain.generateProject(transcript, codeLanguage, existing, live = currentLiveMode)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = "Kod üretimi tamamlanamadı: " + (error.message ?: "bilinmeyen hata")
                setPhase(TaskPhase.FAILED)
                onReply(message)
                history.append("Görev durdu: " + message.take(200))
                return
            }
            // A cancel, pause or redirect may arrive while the network call is running.
            currentCoroutineContext().ensureActive()
            currentArtifacts = project.files.associate { it.fileName.lowercase() to it.code }
            history.append("Kod ajanı hazırladı: " + project.files.joinToString(", ") { it.fileName })
            setHud(
                headline = (if (currentLiveMode) "Kod hazır, gerçek editörde yazılacak: " else "Kod hazır: ") +
                    project.files.joinToString(", ") { it.fileName }.take(80),
                detail = project.summary.take(140),
                step = startTurn + 1
            )
        } else if (reuseRestored) {
            currentArtifacts = restoredArtifacts
            setHud(
                headline = "Hazır kaynak dosyalar: " + restoredArtifacts.keys.joinToString(", ").take(80),
                detail = if (resumed) "Duraklatılan görevden devam ediliyor" else "Önceki adımlardaki kod kullanılacak",
                step = startTurn + 1
            )
        }

        val rootAvailable = withContext(Dispatchers.IO) { RootEngine.isAvailable() }
        val installedApps = ui.installedApps().joinToString("; ") { "${it.first} [${it.second}]" }.take(3_000)
        var observation = screen.snapshot()
        for (turn in startTurn until MAX_TURNS) {
            currentCoroutineContext().ensureActive()
            val stepNumber = turn + 1
            // GÖZLE → ANLA → PLANLA: real accessibility tree + optional frame/OCR, then one AI decision.
            setPhase(TaskPhase.UNDERSTANDING)
            setHud(
                headline = "Ekranı inceliyorum…",
                detail = when {
                    observation.errors.isNotEmpty() -> "Ekranda hata mesajı var"
                    currentLiveMode -> "Canlı mod: gerçek uygulama ekranı"
                    else -> ""
                },
                step = stepNumber
            )
            val frame = if (ScreenFrameProvider.isActive) ScreenFrameProvider.capture() else null
            val ocrText = frame?.let { ScreenshotOcr.recognize(it.bitmap) }
            currentCoroutineContext().ensureActive()
            val result = brain.analyzeNextStep(
                task = transcript,
                screenObservation = observation.toPrompt(),
                recentActions = actionHistory.joinToString("\n"),
                preparedFiles = currentArtifacts,
                workspaceConnected = workspace.isConnected(),
                storageDescription = workspace.storageSummary(),
                liveMode = currentLiveMode,
                installedApps = installedApps,
                screenshotJpeg = frame?.jpeg,
                ocrText = ocrText,
                rootAvailable = rootAvailable,
                detectedLanguage = language
            )
            currentCoroutineContext().ensureActive()
            when (result) {
                BrainResult.NotConfigured -> {
                    val message = "Seçili AI sağlayıcısının API anahtarı kayıtlı değil. AI Ayarları'ndan anahtarını kaydet."
                    setPhase(TaskPhase.FAILED)
                    onReply(message)
                    history.append("Görev durdu: API anahtarı kayıtlı değil.")
                    return
                }
                is BrainResult.Failure -> {
                    setPhase(TaskPhase.FAILED)
                    onReply(result.message)
                    history.append("Görev durdu: " + result.message.take(200))
                    return
                }
                is BrainResult.Success -> {
                    val plan = result.plan
                    val step = plan.steps.firstOrNull()
                    if (step == null || step.action == AgentAction.NONE) {
                        val reply = plan.reply.ifBlank { "Görev tamamlandı." }
                        setPhase(TaskPhase.COMPLETED)
                        setHud(headline = "Görev tamamlandı", detail = reply.take(160), step = stepNumber)
                        history.append("Görev tamamlandı: " + reply.take(240))
                        onReply(reply)
                        return
                    }
                    setPhase(TaskPhase.PLANNING)
                    val safeStep = AgentSafetyPolicy.sanitizeStep(step)

                    // High-impact steps pause and wait for explicit user approval on the HUD.
                    val needsApproval = AgentSafetyPolicy.requiresApproval(safeStep)
                    if (needsApproval) {
                        val summary = approvalSummary(safeStep)
                        history.append("Onay bekleniyor: ${safeStep.action} — ${safeStep.description.take(100)}")
                        val approved = requestApproval(summary, stepNumber, actionHistory.lastOrNull().orEmpty())
                        currentCoroutineContext().ensureActive()
                        if (!approved) {
                            val denied = "Kullanıcı bu işlemi onaylamadı; işlem yapılmadı."
                            actionHistory += "$stepNumber. ${safeStep.action}: ${safeStep.description.take(160)} -> $denied"
                            currentHistory = actionHistory.toList()
                            completedTurns = stepNumber
                            saveCheckpoint(stepNumber)
                            history.append("Adım $stepNumber onaylanmadı: ${safeStep.action} — ${safeStep.description.take(100)}")
                            setHud(
                                headline = "Onaylanmadı",
                                detail = summary.take(140),
                                step = stepNumber,
                                recent = actionHistory.lastOrNull().orEmpty()
                            )
                            observation = screen.snapshot()
                            continue
                        }
                        history.append("Kullanıcı onayladı: ${safeStep.action} — ${safeStep.description.take(100)}")
                    }

                    val actionLabel = describeAction(safeStep)
                    // UYGULA: one real action through UiActions, the storage engine or GitHub.
                    setPhase(TaskPhase.EXECUTING)
                    setHud(
                        headline = "Uyguluyorum: $actionLabel",
                        detail = safeStep.description.take(140),
                        step = stepNumber,
                        recent = actionHistory.lastOrNull().orEmpty()
                    )
                    val eventsBefore = screen.eventCounter()
                    val execution = try {
                        executeStep(safeStep, transcript, confirmed = needsApproval, stepNumber = stepNumber)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        ActionResult(false, "Adım yürütülemedi: " + (error.message ?: "bilinmeyen hata").take(120))
                    }
                    currentCoroutineContext().ensureActive()
                    val resultText = execution.message
                    actionHistory += "$stepNumber. ${safeStep.action}: ${safeStep.description.take(160)} -> ${resultText.take(260)}"
                    currentHistory = actionHistory.toList()
                    completedTurns = stepNumber
                    saveCheckpoint(stepNumber)
                    // DOĞRULA: read the real screen again after the action settles.
                    setPhase(TaskPhase.VERIFYING)
                    setHud(
                        headline = "Sonucu doğruluyorum…",
                        detail = resultText.replace('\n', ' ').take(140),
                        step = stepNumber,
                        recent = "Son: $actionLabel"
                    )
                    history.append(
                        "Adım $stepNumber: ${safeStep.action} — ${safeStep.description.take(120)} → " +
                            resultText.replace('\n', ' ').take(160)
                    )
                    if (execution.fatal) {
                        setPhase(TaskPhase.FAILED)
                        onReply(resultText)
                        history.append("Görev durdu: " + resultText.replace('\n', ' ').take(180))
                        return
                    }
                    if (execution.uiChanged) {
                        val longWait = safeStep.action in setOf(
                            AgentAction.OPEN_APP, AgentAction.CLOSE_APP, AgentAction.OPEN_URL, AgentAction.OPEN_PREVIEW,
                            AgentAction.OPEN_SETTINGS, AgentAction.BACK, AgentAction.HOME, AgentAction.RECENTS
                        )
                        awaitScreenChange(
                            eventsBefore,
                            if (longWait) LONG_SETTLE_TIMEOUT_MS else SHORT_SETTLE_TIMEOUT_MS
                        )
                        currentCoroutineContext().ensureActive()
                    }
                    observation = screen.snapshot()
                }
            }
        }
        val limitReply = "Bu görev için adım sınırına ulaştım. İstersen devam et diyebilirsin."
        setPhase(TaskPhase.FAILED)
        setHud(headline = "Adım sınırına ulaşıldı", detail = limitReply, step = MAX_TURNS)
        onReply(limitReply)
        history.append("Görev adım sınırına ulaştı.")
    }

    /** Waits for Android window/content-change events instead of a fixed sleep. */
    private suspend fun awaitScreenChange(eventsBefore: Long, timeoutMs: Long) {
        delay(MIN_SETTLE_MS)
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (screen.eventCounter() == eventsBefore && SystemClock.uptimeMillis() < deadline) {
            delay(35L)
        }
        if (screen.eventCounter() != eventsBefore) {
            delay(100L)
        }
    }

    // ------------------------------------------------------------------
    // Approval
    // ------------------------------------------------------------------

    private suspend fun requestApproval(summary: String, stepNumber: Int, recent: String): Boolean =
        suspendCancellableCoroutine { continuation ->
            approvalContinuation = continuation
            hudApproval = summary
            setHud(headline = "Onay gerekiyor", detail = summary.take(140), step = stepNumber, recent = recent)
            continuation.invokeOnCancellation {
                if (approvalContinuation === continuation) approvalContinuation = null
                hudApproval = null
            }
        }

    private fun clearApproval() {
        approvalContinuation = null
        hudApproval = null
    }

    private fun approvalSummary(step: AgentStep): String = when (step.action) {
        AgentAction.TAP, AgentAction.DOUBLE_TAP, AgentAction.LONG_PRESS ->
            "Riskli dokunma: \"${step.target.take(60)}\". ${step.description.take(90)}"
        AgentAction.DELETE_PATH -> "Dosya/klasör silinecek: ${step.target.take(80)}"
        AgentAction.RESTORE_FILE -> "Dosya önceki yedekten geri yüklenecek: ${step.target.take(80)}"
        AgentAction.RUN_COMMAND -> "Root komutu çalıştırılacak: ${step.value.take(80)}"
        AgentAction.GITHUB_PUSH -> "GitHub'a yazılacak: ${step.target.take(80)}"
        AgentAction.GITHUB_BRANCH -> "GitHub branch oluşturulacak: ${step.value.take(60)}"
        AgentAction.GITHUB_PR -> "GitHub pull request oluşturulacak: ${step.target.take(60)}"
        AgentAction.GITHUB_ACTIONS -> "GitHub Actions workflow tetiklenecek: ${step.value.take(60)}"
        else -> "${step.action}: ${step.description.take(100)}"
    }

    // ------------------------------------------------------------------
    // Action execution
    // ------------------------------------------------------------------

    private suspend fun executeStep(
        step: AgentStep,
        originalTask: String,
        confirmed: Boolean,
        stepNumber: Int
    ): ActionResult {
        // Live mode guarantees the visible workflow: files and shell commands cannot be
        // produced in the background while the user is watching real apps.
        if (currentLiveMode && step.action in LIVE_BLOCKED_ACTIONS) {
            return ActionResult(false, liveBlockedMessage(step.action))
        }
        return when (step.action) {
        AgentAction.OPEN_APP -> ui.openApp(step.target)
        AgentAction.CLOSE_APP -> closeApp(step.target)
        AgentAction.TAP -> ui.tap(step.target, confirmed)
        AgentAction.LONG_PRESS -> ui.longPress(step.target, confirmed)
        AgentAction.DOUBLE_TAP -> ui.doubleTap(step.target, confirmed)
        AgentAction.DRAG -> ui.drag(step.target, step.value)
        AgentAction.SWIPE -> ui.swipe(step.target)
        AgentAction.SCROLL -> ui.scroll(step.target, step.value)
        AgentAction.TYPE_TEXT -> {
            val progress: ((Int, Int) -> Unit)? = if (currentLiveMode) { typed, total ->
                val percent = if (total == 0) 100 else (typed * 100 / total).coerceIn(0, 100)
                setHud(
                    headline = "Canlı yazılıyor (%$percent)",
                    detail = step.description.take(50) + " · $typed/$total karakter",
                    step = stepNumber,
                    recent = hudRecent
                )
            } else null
            ui.typeText(step.value, live = currentLiveMode, onProgress = progress)
        }
        AgentAction.TYPE_ARTIFACT -> typeArtifact(step, stepNumber)
        AgentAction.CLEAR_TEXT -> ui.clearText()
        AgentAction.COPY_TEXT -> ui.copyText(step.value)
        AgentAction.PASTE_TEXT -> ui.pasteText()
        AgentAction.BACK -> ui.back()
        AgentAction.HOME -> ui.home()
        AgentAction.RECENTS -> ui.recents()
        AgentAction.OPEN_URL -> ui.openUrl(step.target)
        AgentAction.OPEN_SETTINGS -> ui.openSettings(step.target)
        AgentAction.RUN_COMMAND -> runCommand(step.value)
        AgentAction.WAIT -> {
            val waitMs = step.value.toLongOrNull()?.coerceIn(150L, 10_000L) ?: 600L
            delay(waitMs)
            ActionResult(true, "Beklendi ($waitMs ms).", uiChanged = false)
        }
        AgentAction.INSPECT_SCREEN -> ActionResult(true, "Ekran yeniden okunuyor.", uiChanged = false)
        AgentAction.LIST_FILES, AgentAction.READ_FILE, AgentAction.WRITE_FILE, AgentAction.RESTORE_FILE,
        AgentAction.CREATE_FOLDER, AgentAction.RENAME_PATH, AgentAction.DELETE_PATH, AgentAction.COPY_PATH,
        AgentAction.MOVE_PATH, AgentAction.EXTRACT_ZIP, AgentAction.OPEN_PREVIEW -> {
            if (!workspace.isConnected()) {
                ActionResult(
                    ok = false,
                    message = "Depolama erişimi yok. Kullanıcı Sistem İzinleri ekranından tüm dosyalara erişim iznini vermeli veya Bağlantılar ekranından bir klasör eklemeli.",
                    fatal = true,
                    uiChanged = false
                )
            } else {
                executeFileStep(step, originalTask)
            }
        }
        AgentAction.GITHUB_REPOS, AgentAction.GITHUB_READ, AgentAction.GITHUB_PUSH,
        AgentAction.GITHUB_BRANCH, AgentAction.GITHUB_PR, AgentAction.GITHUB_ACTIONS -> executeGithubStep(step)
        AgentAction.NONE -> ActionResult(true, "İşlem yok.", uiChanged = false)
        }
    }

    private suspend fun executeFileStep(step: AgentStep, originalTask: String): ActionResult = when (step.action) {
        AgentAction.LIST_FILES -> withContext(Dispatchers.IO) {
            workspace.list(step.target).fold(
                onSuccess = { list ->
                    ActionResult(
                        true,
                        "Klasör içeriği (${list.size}): " +
                            list.joinToString(", ") { it.name + if (it.isDirectory) "/" else "" }.take(900)
                    )
                },
                onFailure = { ActionResult(false, it.message ?: "Klasör listelenemedi.") }
            )
        }
        AgentAction.READ_FILE -> withContext(Dispatchers.IO) {
            workspace.readText(step.target, 9_000).fold(
                onSuccess = { text -> ActionResult(true, "Dosya: ${step.target}\n$text") },
                onFailure = { ActionResult(false, it.message ?: "Dosya okunamadı.") }
            )
        }
        AgentAction.WRITE_FILE -> writeFile(step)
        AgentAction.RESTORE_FILE -> withContext(Dispatchers.IO) { resultToAction(workspace.restore(step.target)) }
        AgentAction.CREATE_FOLDER -> withContext(Dispatchers.IO) { resultToAction(workspace.createFolder(step.target)) }
        AgentAction.RENAME_PATH -> withContext(Dispatchers.IO) { resultToAction(workspace.rename(step.target, step.value)) }
        AgentAction.DELETE_PATH -> {
            if (!AgentSafetyPolicy.taskExplicitlyRequestsDelete(originalTask)) {
                ActionResult(
                    ok = false,
                    message = "Silme yalnızca görev açıkça silmeyi istediğinde yapılır. Güvenlik nedeniyle silinmedi.",
                    fatal = true,
                    uiChanged = false
                )
            } else {
                withContext(Dispatchers.IO) { resultToAction(workspace.delete(step.target)) }
            }
        }
        AgentAction.COPY_PATH -> withContext(Dispatchers.IO) { resultToAction(workspace.copy(step.target, step.value)) }
        AgentAction.MOVE_PATH -> withContext(Dispatchers.IO) { resultToAction(workspace.move(step.target, step.value)) }
        AgentAction.EXTRACT_ZIP -> withContext(Dispatchers.IO) { resultToAction(workspace.extractZip(step.target, step.value)) }
        AgentAction.OPEN_PREVIEW -> {
            val preview = withContext(Dispatchers.IO) { LocalPreviewServer.createPreview(context, step.target) }
            preview.fold(
                onSuccess = { url ->
                    val opened = ui.openUrl(url)
                    ActionResult(
                        ok = opened.ok,
                        message = if (opened.ok) "Önizleme tarayıcıda açıldı: $url" else opened.message,
                        fatal = opened.fatal,
                        uiChanged = opened.ok
                    )
                },
                onFailure = { ActionResult(false, it.message ?: "Önizleme oluşturulamadı.") }
            )
        }
        else -> ActionResult(false, "Desteklenmeyen dosya işlemi.")
    }

    private suspend fun executeGithubStep(step: AgentStep): ActionResult = when (step.action) {
        AgentAction.GITHUB_REPOS -> github.listRepos().toActionResult("Depolar listelenemedi.")
        AgentAction.GITHUB_READ -> {
            val parsed = parseRepoPath(step.target)
            if (parsed == null) {
                ActionResult(false, "GitHub hedefi 'owner/repo/dosya/yolu' biçiminde olmalı.")
            } else {
                github.readFile(parsed.first, parsed.second, parsed.rest).toActionResult("GitHub dosyası okunamadı.")
            }
        }
        AgentAction.GITHUB_PUSH -> {
            val parsed = parseRepoPath(step.target)
            if (parsed == null) {
                ActionResult(false, "GitHub hedefi 'owner/repo/dosya/yolu' biçiminde olmalı.")
            } else if (!workspace.isConnected()) {
                ActionResult(false, "GitHub'a göndermek için depolama erişimi gerekli: Sistem İzinleri'nden tüm dosyalara erişim izni ver veya Bağlantılar'dan klasör ekle.")
            } else {
                val parts = step.value.split('|', limit = 2).map { it.trim() }
                val message = parts.getOrElse(0) { "" }
                val branch = parts.getOrElse(1) { "" }
                withContext(Dispatchers.IO) { workspace.readText(parsed.rest, 1_000_000) }.fold(
                    onSuccess = { text ->
                        github.pushFile(parsed.first, parsed.second, parsed.rest, text, message, branch)
                            .toActionResult("GitHub'a gönderilemedi.")
                    },
                    onFailure = { ActionResult(false, it.message ?: "Yerel dosya okunamadı: ${parsed.rest}") }
                )
            }
        }
        AgentAction.GITHUB_BRANCH -> {
            val repo = parseRepo(step.target)
            if (repo == null) {
                ActionResult(false, "GitHub hedefi 'owner/repo' biçiminde olmalı.")
            } else if (step.value.isBlank()) {
                github.listBranches(repo.first, repo.second).toActionResult("Branch listesi alınamadı.")
            } else {
                val parts = step.value.split('|').map { it.trim() }
                github.createBranch(repo.first, repo.second, parts.getOrElse(0) { "" }, parts.getOrElse(1) { "" })
                    .toActionResult("Branch oluşturulamadı.")
            }
        }
        AgentAction.GITHUB_PR -> {
            val repo = parseRepo(step.target)
            if (repo == null) {
                ActionResult(false, "GitHub hedefi 'owner/repo' biçiminde olmalı.")
            } else {
                val parts = step.value.split('|', limit = 4).map { it.trim() }
                github.createPullRequest(
                    owner = repo.first,
                    repo = repo.second,
                    head = parts.getOrElse(0) { "" },
                    base = parts.getOrElse(1) { "" },
                    title = parts.getOrElse(2) { "" },
                    body = parts.getOrElse(3) { "" }
                ).toActionResult("Pull request oluşturulamadı.")
            }
        }
        AgentAction.GITHUB_ACTIONS -> {
            val repo = parseRepo(step.target)
            if (repo == null) {
                ActionResult(false, "GitHub hedefi 'owner/repo' biçiminde olmalı.")
            } else if (step.value.isBlank()) {
                github.listWorkflowRuns(repo.first, repo.second).toActionResult("Actions çalışmaları okunamadı.")
            } else {
                github.dispatchWorkflow(repo.first, repo.second, step.value).toActionResult("Workflow tetiklenemedi.")
            }
        }
        else -> ActionResult(false, "Desteklenmeyen GitHub işlemi.")
    }

    private fun <T> Result<T>.toActionResult(errorFallback: String): ActionResult = fold(
        onSuccess = { ActionResult(true, it.toString()) },
        onFailure = { ActionResult(false, it.message ?: errorFallback) }
    )

    private suspend fun runCommand(command: String): ActionResult {
        val clean = command.trim()
        if (clean.isBlank()) return ActionResult(false, "Çalıştırılacak komut boş.")
        if (clean.length > 2_000) return ActionResult(false, "Komut çok uzun (en fazla 2000 karakter).")
        val rooted = withContext(Dispatchers.IO) {
            if (!RootEngine.isAvailable(refresh = true)) null else RootEngine.run(clean)
        }
        if (rooted == null) {
            return ActionResult(
                false,
                "Root erişimi yok (su çalışmıyor). Komut çalıştırılmadı; erişilebilirlik adımları veya dosya eylemleriyle devam et."
            )
        }
        val output = rooted.output.take(1_500).ifBlank { "(çıktı yok)" }
        val prefix = if (rooted.ok) "Komut çalıştı (exit 0):\n" else "Komut hata verdi (exit ${rooted.exitCode}):\n"
        return ActionResult(rooted.ok, prefix + output)
    }

    private suspend fun closeApp(target: String): ActionResult {
        val query = target.trim()
        if (query.isBlank()) return ActionResult(false, "Kapatılacak uygulama adı boş.")
        val pkg = resolvePackage(query) ?: return ActionResult(false, "'$query' adlı yüklü uygulama bulunamadı.")
        if (pkg == context.packageName) {
            return ActionResult(false, "ANON SKY kendi kendini kapatamaz; görevi durdurmak için DUR düğmesini kullan.")
        }
        val rooted = withContext(Dispatchers.IO) {
            if (!RootEngine.isAvailable()) null else RootEngine.run("am force-stop $pkg")
        }
        if (rooted != null) {
            return if (rooted.ok) ActionResult(true, "Uygulama kapatıldı (root): $pkg", uiChanged = true)
            else ActionResult(false, "Uygulama root ile kapatılamadı: ${rooted.output.take(200)}")
        }
        // No root: open Recents and swipe the app's card away.
        val recentsResult = ui.recents()
        if (!recentsResult.ok) return ActionResult(false, "Root yok ve son uygulamalar ekranı açılamadı.")
        delay(650L)
        val snapshot = screen.snapshot()
        val match = snapshot.elements.firstOrNull { element ->
            element.label.contains(query, ignoreCase = true) && element.bounds.width() > 0
        }
        if (match != null) {
            val dismissed = ui.swipeUpFrom(match.bounds.exactCenterX(), match.bounds.exactCenterY())
            if (dismissed) {
                return ActionResult(true, "'$query' son uygulamalar kartından yukarı kaydırılarak kapatıldı (root yok).", uiChanged = true)
            }
        }
        return ActionResult(false, "Root yok. '$query' son uygulamalar ekranında bulunamadı; kullanıcı uygulamayı elle kapatabilir.")
    }

    private fun resolvePackage(query: String): String? {
        val pm = context.packageManager
        if (pm.getLaunchIntentForPackage(query) != null) return query
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = runCatching { pm.queryIntentActivities(launcher, 0) }.getOrDefault(emptyList())
            .filter { it.activityInfo.packageName != context.packageName }
        val exact = candidates.firstOrNull { it.loadLabel(pm).toString().equals(query, ignoreCase = true) }
        val partial = candidates.firstOrNull { it.loadLabel(pm).toString().contains(query, ignoreCase = true) }
        return (exact ?: partial)?.activityInfo?.packageName
    }

    private suspend fun writeFile(step: AgentStep): ActionResult {
        val clean = workspace.normalizePath(step.target)?.takeIf { it.isNotBlank() }
            ?: return ActionResult(false, "Dosya yolu geçersiz: ${step.target.take(80)}")
        val artifact = currentArtifacts[clean.substringAfterLast('/').lowercase()]
        val content = if (step.value.isNotBlank()) step.value else artifact
        if (content.isNullOrBlank()) {
            return ActionResult(false, "'$clean' için yazılacak içerik boş ve bu adda hazır kod dosyası yok.")
        }
        return withContext(Dispatchers.IO) {
            workspace.writeText(clean, content).fold(
                onSuccess = { ActionResult(true, "Dosya kaydedildi: $clean (${content.length} karakter).") },
                onFailure = { ActionResult(false, it.message ?: "Dosya yazılamadı.") }
            )
        }
    }

    private fun resultToAction(result: Result<String>): ActionResult = result.fold(
        onSuccess = { ActionResult(true, it) },
        onFailure = { ActionResult(false, it.message ?: "Dosya işlemi başarısız.") }
    )

    private suspend fun gatherExistingWorkspaceFiles(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        if (!workspace.isConnected()) return@withContext emptyList()
        val result = mutableListOf<Pair<String, String>>()
        val entries = workspace.list("").getOrNull() ?: return@withContext emptyList()
        for (entry in entries.filter { !it.isDirectory && isTextCodeFile(it.name) }.take(3)) {
            if (result.sumOf { it.second.length } > 18_000) break
            workspace.readText(entry.path, 8_000).getOrNull()?.let { result += entry.path to it }
        }
        result
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun publishHud() {
        if (!running) {
            onState(null)
            onHud(null)
            onProgress(null)
            return
        }
        val streamText = if (hudDetail.isBlank()) hudHeadline else hudHeadline + "\n" + hudDetail.take(160)
        onProgress(if (hudListening && hudTranscript.isNotBlank()) streamText + "\n“" + hudTranscript + "”" else streamText)
        onState(
            LiveTaskState(
                running = true,
                paused = false,
                task = hudTask,
                step = hudStep,
                maxSteps = MAX_TURNS,
                headline = hudHeadline,
                detail = hudDetail,
                recent = hudRecent,
                listening = hudListening,
                transcript = hudTranscript
            )
        )
        onHud(
            OrbitHudState(
                step = hudStep,
                maxSteps = MAX_TURNS,
                headline = hudHeadline,
                detail = hudDetail,
                recent = hudRecent,
                listening = hudListening,
                transcript = hudTranscript,
                approval = hudApproval
            )
        )
    }

    private fun setHud(
        headline: String,
        detail: String = "",
        step: Int = hudStep,
        recent: String = hudRecent
    ) {
        hudHeadline = headline
        hudDetail = detail
        hudStep = step
        hudRecent = recent
        publishHud()
    }

    private fun resetHud() {
        hudStep = 0
        hudHeadline = ""
        hudDetail = ""
        hudRecent = ""
        hudTask = ""
        hudListening = false
        hudTranscript = ""
        hudApproval = null
    }

    private fun saveCheckpoint(step: Int) {
        val array = JSONArray()
        currentHistory.forEach(array::put)
        val artifactsJson = JSONObject()
        currentArtifacts.forEach { (name, code) -> artifactsJson.put(name, code) }
        prefs.edit()
            .putString("task", currentTask)
            .putString("language", currentLanguage)
            .putString("history", array.toString())
            .putString("artifacts", artifactsJson.toString())
            .putInt("step", step)
            .apply()
    }

    private fun savePaused() {
        saveCheckpoint(completedTurns)
    }

    private fun clearPaused() {
        prefs.edit().clear().apply()
    }

    private fun restorePausedUi() {
        val task = prefs.getString("task", null)?.takeIf { it.isNotBlank() } ?: return
        val savedStep = prefs.getInt("step", 0).coerceIn(0, MAX_TURNS)
        val savedHistory = parseHistory(prefs.getString("history", null))
        onState(
            LiveTaskState(
                running = false,
                paused = true,
                task = task.take(300),
                step = savedStep,
                maxSteps = MAX_TURNS,
                headline = "Yarım kalan görev",
                detail = "Devam etmek için dokun veya 'devam et' de",
                recent = savedHistory.lastOrNull().orEmpty().take(300)
            )
        )
    }

    private fun parseHistory(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    array.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseArtifacts(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = json.optString(key)
                    if (key.isNotBlank() && value.isNotBlank()) put(key, value)
                }
            }
        }.getOrDefault(emptyMap())
    }

    /**
     * LIVE mode: the user wants to watch real apps do the work (open editor, type code
     * visibly, save, open browser, run, verify). Background file creation stays available
     * in normal mode.
     */
    private fun detectLiveMode(text: String): Boolean {
        val t = text.lowercase()
        if (LIVE_HINTS_TR.any { t.contains(it) }) return true
        return LIVE_HINTS_EN.any { hint ->
            if (hint.contains(' ')) t.contains(hint)
            else Regex("(?<![a-z])${Regex.escape(hint)}(?![a-z])").containsMatchIn(t)
        }
    }

    private suspend fun typeArtifact(step: AgentStep, stepNumber: Int): ActionResult {
        val requested = step.target.trim()
        val available = currentArtifacts.keys.joinToString(", ").ifBlank { "yok" }
        if (requested.isBlank()) {
            return ActionResult(false, "TYPE_ARTIFACT için hedef dosya adı gerekli (ör. index.html). Hazır dosyalar: $available")
        }
        val key = requested.substringAfterLast('/').lowercase()
        val code = currentArtifacts[key]
            ?: return ActionResult(false, "Hazır kod dosyası bulunamadı: $requested. Hazır dosyalar: $available")
        val fileName = requested.substringAfterLast('/')
        return ui.typeArtifact(fileName, code) { typed, total ->
            val percent = if (total == 0) 100 else (typed * 100 / total).coerceIn(0, 100)
            setHud(
                headline = "Canlı yazılıyor (%$percent)",
                detail = "$fileName · $typed/$total karakter editörde görünüyor",
                step = stepNumber,
                recent = hudRecent
            )
        }
    }

    private fun liveBlockedMessage(action: AgentAction): String = when (action) {
        AgentAction.WRITE_FILE ->
            "Canlı mod etkin: WRITE_FILE engellendi. Kodu gerçek kod editöründe görünür şekilde yaz: OPEN_APP → editörde dosyayı aç → TYPE_ARTIFACT → kaydet."
        AgentAction.CREATE_FOLDER ->
            "Canlı mod etkin: CREATE_FOLDER engellendi. Klasörü editörün veya dosya yöneticisinin arayüzünden oluştur."
        AgentAction.RUN_COMMAND ->
            "Canlı mod etkin: RUN_COMMAND engellendi. Komutu terminal uygulamasının arayüzünde görünür şekilde çalıştır; web projeleri için OPEN_PREVIEW kullan."
        else -> "Canlı mod etkin: ${action.name} arka planda engellendi; gerçek uygulama arayüzünü kullan."
    }

    private fun detectCodeLanguage(text: String): String? {
        val t = text.lowercase()
        val named = when {
            t.contains("html") || t.contains("htm") -> "HTML"
            t.contains("javascript") || t.contains("java script") || Regex("\\bjs\\b").containsMatchIn(t) -> "JavaScript"
            t.contains("typescript") -> "TypeScript"
            t.contains("css") -> "CSS"
            t.contains("python") -> "Python"
            t.contains("kotlin") -> "Kotlin"
            t.contains("c++") || t.contains("cpp") -> "C++"
            t.contains("c#") || t.contains("csharp") -> "C#"
            t.contains("rust") -> "Rust"
            t.contains("php") -> "PHP"
            t.contains("sql") -> "SQL"
            t.contains("java") -> "Java"
            else -> null
        }
        val hasVerb = CREATION_VERBS.any { t.contains(it) }
        if (named != null) return named.takeIf { hasVerb }
        // Unnamed small app/game requests default to a self-contained HTML file.
        if (hasVerb && APP_HINTS.any { t.contains(it) }) return "HTML"
        return null
    }

    private fun isTextCodeFile(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in CODE_EXTENSIONS
    }

    private data class RepoPath(val first: String, val second: String, val rest: String)

    private fun parseRepoPath(target: String): RepoPath? {
        val parts = target.trim().trim('/').split('/').filter { it.isNotBlank() }
        if (parts.size < 3 || !validRepoPart(parts[0]) || !validRepoPart(parts[1])) return null
        return RepoPath(parts[0], parts[1], parts.drop(2).joinToString("/"))
    }

    private fun parseRepo(target: String): Pair<String, String>? {
        val parts = target.trim().trim('/').split('/').filter { it.isNotBlank() }
        if (parts.size != 2 || !validRepoPart(parts[0]) || !validRepoPart(parts[1])) return null
        return parts[0] to parts[1]
    }

    private fun validRepoPart(value: String): Boolean = Regex("[A-Za-z0-9_.-]{1,100}").matches(value)

    private fun describeAction(step: AgentStep): String = when (step.action) {
        AgentAction.OPEN_APP -> "Uygulama açılıyor: " + step.target.ifBlank { step.description }.take(40)
        AgentAction.CLOSE_APP -> "Uygulama kapatılıyor: " + step.target.ifBlank { step.description }.take(40)
        AgentAction.TAP -> "Dokunuluyor: " + step.target.ifBlank { step.description }.take(40)
        AgentAction.LONG_PRESS -> "Basılı tutuluyor: " + step.target.ifBlank { step.description }.take(40)
        AgentAction.DOUBLE_TAP -> "Çift dokunuluyor: " + step.target.ifBlank { step.description }.take(40)
        AgentAction.DRAG -> "Sürükleniyor: " + step.target.take(24) + " → " + step.value.take(24)
        AgentAction.SWIPE -> "Ekran kaydırılıyor: " + step.target.ifBlank { "aşağı" }.take(20)
        AgentAction.SCROLL -> "Kaydırılıyor: " + step.target.ifBlank { step.description }.take(40)
        AgentAction.TYPE_TEXT -> "Yazılıyor: " + step.description.take(48).ifBlank { "${step.value.length} karakter" }
        AgentAction.TYPE_ARTIFACT -> "Canlı kod yazılıyor: " + step.target.ifBlank { "hazır kod" }.take(40)
        AgentAction.CLEAR_TEXT -> "Metin temizleniyor"
        AgentAction.COPY_TEXT -> "Panoya kopyalanıyor"
        AgentAction.PASTE_TEXT -> "Panodan yapıştırılıyor"
        AgentAction.BACK -> "Geri gidiliyor"
        AgentAction.HOME -> "Ana ekrana dönülüyor"
        AgentAction.RECENTS -> "Son uygulamalar açılıyor"
        AgentAction.OPEN_URL -> "Tarayıcı açılıyor: " + step.target.take(50)
        AgentAction.OPEN_SETTINGS -> "Ayarlar açılıyor: " + step.target.ifBlank { "genel" }.take(30)
        AgentAction.RUN_COMMAND -> "Komut çalıştırılıyor: " + step.value.take(36)
        AgentAction.WAIT -> "Bekleniyor"
        AgentAction.INSPECT_SCREEN -> "Ekran taranıyor"
        AgentAction.LIST_FILES -> "Klasör listeleniyor: " + step.target.ifBlank { "/" }.take(40)
        AgentAction.READ_FILE -> "Dosya okunuyor: " + step.target.take(45)
        AgentAction.WRITE_FILE -> "Dosya yazılıyor: " + step.target.take(45)
        AgentAction.RESTORE_FILE -> "Geri yükleniyor: " + step.target.take(45)
        AgentAction.CREATE_FOLDER -> "Klasör oluşturuluyor: " + step.target.take(45)
        AgentAction.RENAME_PATH -> "Yeniden adlandırılıyor: " + step.target.take(45)
        AgentAction.DELETE_PATH -> "Siliniyor: " + step.target.take(45)
        AgentAction.COPY_PATH -> "Kopyalanıyor: " + step.target.take(45)
        AgentAction.MOVE_PATH -> "Taşınıyor: " + step.target.take(45)
        AgentAction.EXTRACT_ZIP -> "ZIP çıkarılıyor: " + step.target.take(45)
        AgentAction.OPEN_PREVIEW -> "Tarayıcıda önizleniyor: " + step.target.take(45)
        AgentAction.GITHUB_REPOS -> "GitHub depoları listeleniyor"
        AgentAction.GITHUB_READ -> "GitHub dosyası okunuyor: " + step.target.take(45)
        AgentAction.GITHUB_PUSH -> "GitHub'a gönderiliyor: " + step.target.take(45)
        AgentAction.GITHUB_BRANCH -> "GitHub branch: " + step.value.take(40)
        AgentAction.GITHUB_PR -> "Pull request: " + step.target.take(40)
        AgentAction.GITHUB_ACTIONS -> if (step.value.isBlank()) "Actions çalışmaları okunuyor" else "Actions tetikleniyor: " + step.value.take(36)
        AgentAction.NONE -> "Tamamlandı"
    }

    private companion object {
        const val MAX_TURNS = 36
        const val MIN_SETTLE_MS = 130L
        const val SHORT_SETTLE_TIMEOUT_MS = 650L
        const val LONG_SETTLE_TIMEOUT_MS = 1_800L

        /** Background shortcuts that are not allowed while the user watches live apps. */
        val LIVE_BLOCKED_ACTIONS = setOf(AgentAction.WRITE_FILE, AgentAction.CREATE_FOLDER, AgentAction.RUN_COMMAND)

        val LIVE_HINTS_TR = listOf(
            "canlı", "canli", "ekranda", "görünür", "gorunur", "izleyerek", "izleyeyim",
            "göstererek", "bana göster", "ekranda göster", "editörü aç", "editörünü aç", "editörde", "editör içine",
            "kod editör", "uygulamada aç", "uygulamayı aç", "adım adım", "acode", "spck", "treb edit",
            "codeassist", "squircle", "kodex", "gözümün önünde", "elle yaz", "yazarak göster",
            "terminali aç", "terminalde çalıştır"
        )
        val LIVE_HINTS_EN = listOf(
            "live", "visibly", "visible", "on screen", "on-screen", "watch me", "watch it",
            "let me watch", "in the editor", "open the editor", "show me", "step by step",
            "real-time", "realtime", "in the app", "open terminal", "acode", "spck"
        )

        val APP_HINTS = listOf(
            "html", "web", "site", "sayfa", "uygulama", "oyun", "game",
            "hesap makinesi", "hesap makinesı", "sayaç", "sayac", "todo", "yapılacaklar",
            "form", "landing", "portfolyo", "portfolio", "dashboard", "panel"
        )

        val CREATION_VERBS = listOf(
            "kodla", "kod yaz", "kod oluştur", "kod üret", "kod düzelt", "kod ekle",
            "yaz", "oluştur", "üret", "düzelt", "geliştir", "ekle", "tamamla", "yap", "hazırla", "kur",
            "create", "write", "generate", "build", "make", "fix", "debug", "code", "programla", "develop", "implement"
        )

        val CODE_EXTENSIONS = setOf(
            "kt", "kts", "java", "cpp", "c", "h", "hpp", "py", "js", "jsx", "ts", "tsx",
            "html", "htm", "css", "scss", "json", "xml", "gradle", "md", "txt", "yaml", "yml",
            "sh", "rs", "go", "cs", "php", "sql", "toml"
        )
    }
}
