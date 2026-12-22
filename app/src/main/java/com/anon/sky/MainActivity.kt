package com.anon.sky

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccessibilityNew
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anon.sky.voice.VoiceAgentController
import com.anon.sky.voice.VoiceResponseEngine
import com.anon.sky.agent.AgentBrainResult
import com.anon.sky.agent.AIProvider
import com.anon.sky.agent.MultiProviderBrain
import com.anon.sky.agent.ProviderKeyStore
import com.anon.sky.control.RootCapabilityProbe
import com.anon.sky.control.RootState
import com.anon.sky.control.accessibility.AccessibilityCapability
import com.anon.sky.control.accessibility.AccessibilityRuntime
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

private val SkyColors: ColorScheme = darkColorScheme(
    primary = Color(0xFF168BFF),
    onPrimary = Color.White,
    secondary = Color(0xFF38B8FF),
    background = Color(0xFF080D18),
    surface = Color(0xFF101C2E),
    surfaceVariant = Color(0xFF17263B),
    onBackground = Color(0xFFF4F7FC),
    onSurface = Color(0xFFF4F7FC),
    onSurfaceVariant = Color(0xFF9CB1CC)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = SkyColors) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    SkyDashboard()
                }
            }
        }
    }
}

@Composable
private fun SkyDashboard() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val rootProbe = remember { RootCapabilityProbe() }
    var rootState by remember { mutableStateOf<RootState?>(null) }
    var rootReport by remember { mutableStateOf<String?>(null) }
    var checkingRoot by remember { mutableStateOf(false) }
    var accessibilityEnabled by remember {
        mutableStateOf(AccessibilityCapability.isEnabled(context))
    }
    var selectedTab by remember { mutableStateOf(0) }
    var screenReport by remember { mutableStateOf<String?>(null) }
    var voiceStatus by remember { mutableStateOf("Ready for voice commands") }
    var detectedLanguage by remember { mutableStateOf<String?>(null) }
    var heardCommand by remember { mutableStateOf<String?>(null) }
    var partialCommand by remember { mutableStateOf<String?>(null) }
    var isListening by remember { mutableStateOf(false) }
    var isThinking by remember { mutableStateOf(false) }
    var agentReply by remember { mutableStateOf<String?>(null) }
    var agentPlanSummary by remember { mutableStateOf<String?>(null) }
    var pendingPlan by remember { mutableStateOf<com.anon.sky.agent.AgentPlan?>(null) }
    var executionFeedback by remember { mutableStateOf<String?>(null) }
    var stepResults by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    val historyStore = remember(context) { TaskHistoryStore(context) }
    var taskHistory by remember(context) { mutableStateOf(historyStore.readAll()) }
    var taskExecutionJob by remember { mutableStateOf<Job?>(null) }
    var taskRunId by remember { mutableStateOf(0) }
    var isTaskRunning by remember { mutableStateOf(false) }
    val recordTaskHistory: (String) -> Unit = { entry ->
        taskHistory = (taskHistory + entry).takeLast(100)
        historyStore.append(entry)
    }
    val keyStore = remember(context) { ProviderKeyStore(context) }
    var selectedProvider by remember {
        mutableStateOf(AIProvider.fromName(context.getSharedPreferences("anon_sky_settings", 0).getString("selected_provider", null)))
    }
    var apiKeyInput by remember { mutableStateOf("") }
    var providerStatus by remember { mutableStateOf("Bir sağlayıcı seç ve kendi API Key'ini kaydet.") }
    var testingProvider by remember { mutableStateOf(false) }
    val agentBrain = remember(context, keyStore) { MultiProviderBrain(keyStore) { selectedProvider } }
    val voiceResponseEngine = remember(context) { VoiceResponseEngine(context) }
    DisposableEffect(voiceResponseEngine) { onDispose { voiceResponseEngine.shutdown() } }
    val voiceController = remember(context) {
        VoiceAgentController(
            context = context,
            onListeningChanged = { isListening = it },
            onPartialResult = { partialCommand = it },
            onFinalResult = { text, language ->
                heardCommand = text
                partialCommand = null
                if (language != null) detectedLanguage = language
                scope.launch {
                    isThinking = true
                    voiceStatus = "ANON SKY is analyzing your request..."
                    when (val result = agentBrain.analyze(text, language)) {
                        is AgentBrainResult.Success -> {
                            pendingPlan = result.plan
                            executionFeedback = null
                            stepResults = emptyMap()
                            taskHistory = listOf("Görev planı oluşturuldu: " + result.plan.intent)
                            historyStore.replace(taskHistory)
                            agentReply = result.plan.reply
                            agentPlanSummary = if (result.plan.steps.isEmpty()) {
                                "No device actions proposed."
                            } else {
                                result.plan.steps.mapIndexed { index, step ->
                                    "${index + 1}. ${step.action}: ${step.description} " +
                                        "· ${step.risk} · confirmation required"
                                }.joinToString("\n")
                            }
                            voiceStatus = "AI reasoning completed · device actions are not executed"
                            voiceResponseEngine.speak(
                                result.plan.reply,
                                result.plan.language.takeUnless { it == "und" } ?: language
                            )
                        }
                        AgentBrainResult.NotConfigured -> {
                            agentReply = "No API Key is saved for the selected AI provider. Open Settings and add your Gemini, OpenAI or Grok key."
                            pendingPlan = null
                            agentPlanSummary = null
                            voiceStatus = "API Key required · open AI provider settings"
                        }
                        is AgentBrainResult.Failure -> {
                            agentReply = result.message
                            pendingPlan = null
                            agentPlanSummary = null
                            voiceStatus = "AI request failed"
                        }
                    }
                    isThinking = false
                }
            },
            onLanguageDetected = { detectedLanguage = it },
            onError = { voiceStatus = it; partialCommand = null }
        )
    }
    DisposableEffect(voiceController) { onDispose { voiceController.destroy() } }
    val microphonePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) voiceController.startListening()
        else voiceStatus = "Mikrofon izni verilmedi"
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accessibilityEnabled = AccessibilityCapability.isEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = Color(0xFF0D1727)) {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Outlined.Hub, contentDescription = null) },
                    label = { Text("Kontrol") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Outlined.History, contentDescription = null) },
                    label = { Text("Görevler") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                    label = { Text("Ayarlar") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = { Icon(Icons.Outlined.Code, contentDescription = null) },
                    label = { Text("Code") }
                )
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        "ANON SKY",
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 2.sp
                    )
                    Text(
                        "MOBILE AI CONTROL CENTER",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 10.sp,
                        letterSpacing = 2.sp
                    )
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF102B50)
                ) {
                    Icon(
                        Icons.Outlined.Hub,
                        contentDescription = "ANON SKY",
                        tint = Color(0xFF38B8FF),
                        modifier = Modifier.padding(12.dp).size(28.dp)
                    )
                }
            }

            when (selectedTab) {
                0 -> {
                    VoiceAgentCard(
                        isListening = isListening,
                        isThinking = isThinking,
                        status = voiceStatus,
                        language = detectedLanguage,
                        recognizedText = partialCommand ?: heardCommand,
                        aiReply = agentReply,
                        planSummary = agentPlanSummary,
                        onMicClick = {
                            if (isListening) voiceController.stopListening()
                            else if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                                voiceController.startListening()
                            else microphonePermission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    )
                    CoreStatusCard(aiConfigured = keyStore.hasKey(selectedProvider), providerName = selectedProvider.title)

                    pendingPlan?.let { plan ->
                        ActionApprovalCard(
                            plan = plan,
                            feedback = executionFeedback,
                            stepResults = stepResults,
                            isTaskRunning = isTaskRunning,
                            accessibilityReady = accessibilityEnabled && AccessibilityRuntime.isConnected,
                            onExecute = { index, step ->
                                if (!isTaskRunning) {
                                    isTaskRunning = true
                                    val thisRunId = taskRunId + 1
                                    taskRunId = thisRunId
                                    taskExecutionJob = scope.launch {
                                        try {
                                            val result = if (step.action == com.anon.sky.agent.AgentAction.WAIT) {
                                                val waitMs = (step.value.toLongOrNull() ?: 1000L).coerceIn(250L, 5000L)
                                                delay(waitMs)
                                                "Bekleme tamamlandı (" + waitMs + " ms)."
                                            } else {
                                                AccessibilityRuntime.executeApprovedStep(step)
                                            }
                                            executionFeedback = result
                                            stepResults = stepResults + (index to result)
                                            recordTaskHistory("Adım " + (index + 1) + ": " + step.action + " — " + result)
                                            if (step.action != com.anon.sky.agent.AgentAction.INSPECT_SCREEN &&
                                                result.contains("komutu gönderildi", ignoreCase = true)) {
                                                delay(900)
                                                val verification = AccessibilityRuntime.inspectActiveWindow()
                                                    ?: "Ekran doğrulaması alınamadı; servis bağlı değil."
                                                val combined = result + "\nEkran kontrolü:\n" + verification
                                                executionFeedback = combined
                                                stepResults = stepResults + (index to combined)
                                                recordTaskHistory("Doğrulama " + (index + 1) + ": " + verification)
                                            }
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            recordTaskHistory("Adım " + (index + 1) + " iptal edildi.")
                                            throw cancelled
                                        } catch (error: Exception) {
                                            val message = error.message ?: "Beklenmeyen görev hatası."
                                            executionFeedback = message
                                            stepResults = stepResults + (index to message)
                                            recordTaskHistory("Adım " + (index + 1) + " hata: " + message)
                                        } finally {
                                            if (taskRunId == thisRunId) {
                                                isTaskRunning = false
                                                taskExecutionJob = null
                                            }
                                        }
                                    }
                                }
                            },
                            onCancel = {
                                taskRunId += 1
                                taskExecutionJob?.cancel()
                                taskExecutionJob = null
                                isTaskRunning = false
                                pendingPlan = null
                                stepResults = emptyMap()
                                executionFeedback = "Görev kullanıcı tarafından iptal edildi."
                                recordTaskHistory("Görev iptal edildi.")
                            }
                        )
                    }
                    Text(
                        "CİHAZ KONTROL MOTORLARI",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp
                    )
                    CapabilityCard(
                        title = "Root Engine",
                        description = "Root erişimini yalnızca sen istediğinde test eder.",
                        status = when (rootState) {
                            RootState.AVAILABLE -> "Root erişimi onaylandı"
                            RootState.NOT_AVAILABLE -> "Root erişimi yok veya reddedildi"
                            RootState.TIMED_OUT -> "Root yanıt vermedi"
                            RootState.ERROR -> "Kontrol sırasında hata"
                            null -> "Henüz kontrol edilmedi"
                        },
                        icon = { Icon(Icons.Outlined.Security, contentDescription = null) },
                        actionLabel = if (checkingRoot) "Kontrol ediliyor..." else "Root durumunu kontrol et",
                        actionEnabled = !checkingRoot,
                        onAction = {
                            scope.launch {
                                checkingRoot = true
                                val diagnostics = rootProbe.inspect()
                                rootState = diagnostics.state
                                rootReport = diagnostics.summary
                                checkingRoot = false
                            }
                        }
                    )
                    rootReport?.let { report ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF101C2E)),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "ROOT DIAGNOSTICS",
                                    color = MaterialTheme.colorScheme.secondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    report,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp
                                )
                                Text(
                                    "Yönetici adı yalnızca su sürüm çıktısından tahmin edilir; kesin tespit olmayabilir.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 10.sp
                                )
                            }
                        }
                    }
                    CapabilityCard(
                        title = "Accessibility Engine",
                        description = "Android erişilebilirlik izniyle ekran etkileşimi altyapısı.",
                        status = if (accessibilityEnabled) "Etkin" else "Kullanıcı izni bekleniyor",
                        icon = { Icon(Icons.Outlined.AccessibilityNew, contentDescription = null) },
                        actionLabel = if (accessibilityEnabled) "Durumu yenile" else "Erişilebilirlik ayarlarını aç",
                        actionEnabled = true,
                        onAction = {
                            if (!accessibilityEnabled) {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            } else {
                                accessibilityEnabled = AccessibilityCapability.isEnabled(context)
                            }
                        }
                    )
                    CapabilityCard(
                        title = "Screen Intelligence",
                        description = "Yalnızca sen istediğinde görünür arayüz öğelerini cihaz üzerinde analiz eder.",
                        status = if (AccessibilityRuntime.isConnected) "Servis bağlı" else "Servis bağlantısı bekleniyor",
                        icon = { Icon(Icons.Outlined.Hub, contentDescription = null) },
                        actionLabel = "Ekranı analiz et",
                        actionEnabled = accessibilityEnabled,
                        onAction = {
                            screenReport = AccessibilityRuntime.inspectActiveWindow()
                                ?: "Kontrol servisi henüz bağlanmadı. Erişilebilirlik iznini açıp tekrar dene."
                        }
                    )
                    screenReport?.let { report ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = Color(0xFF101C2E)),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("EKRAN ANALİZİ", color = MaterialTheme.colorScheme.secondary,
                                    fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text(report, color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 12.sp, lineHeight = 18.sp)
                                OutlinedButton(onClick = { screenReport = null }) {
                                    Text("Sonucu temizle")
                                }
                            }
                        }
                    }
                    Text(
                        "GÜVENLİK NOTU",
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp
                    )
                    Text(
                        "Kontrol servisleri yalnızca açıkça verdiğin Android izinleriyle çalışır. " +
                            "Bu temel sürüm ekrandaki kişisel metinleri toplamıyor ve otomatik işlem yapmıyor.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                }
                1 -> EmptyState(
                    title = "Görev geçmişi",
                    detail = if (taskHistory.isEmpty()) "Henüz görev kaydı yok." else taskHistory.joinToString("\n\n")
                )
                2 -> ProviderSettingsScreen(
                    selectedProvider = selectedProvider,
                    apiKeyInput = apiKeyInput,
                    status = providerStatus,
                    hasSavedKey = keyStore.hasKey(selectedProvider),
                    isTesting = testingProvider,
                    onSelectProvider = { provider ->
                        selectedProvider = provider
                        context.getSharedPreferences("anon_sky_settings", 0).edit()
                            .putString("selected_provider", provider.name).apply()
                        apiKeyInput = ""
                        providerStatus = "${provider.title} seçildi. Kendi API Key'ini gir."
                    },
                    onKeyChange = { apiKeyInput = it },
                    onSave = {
                        runCatching { keyStore.save(selectedProvider, apiKeyInput) }
                            .onSuccess {
                                apiKeyInput = ""
                                providerStatus = "${selectedProvider.title} API Key güvenli depoya kaydedildi."
                            }
                            .onFailure { providerStatus = it.message ?: "API Key kaydedilemedi." }
                    },
                    onTest = {
                        scope.launch {
                            testingProvider = true
                            providerStatus = "${selectedProvider.title} bağlantısı test ediliyor..."
                            try {
                                providerStatus = agentBrain.testConnection(selectedProvider)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                providerStatus = error.message ?: "Bağlantı testi tamamlanamadı."
                            } finally {
                                testingProvider = false
                            }
                        }
                    },
                    onDelete = {
                        keyStore.delete(selectedProvider)
                        providerStatus = "${selectedProvider.title} API Key silindi."
                    }
                )
                3 -> CodeModeScreen(
                    brain = agentBrain,
                    providerName = selectedProvider.title
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}



@Composable
private fun ActionApprovalCard(
    plan: com.anon.sky.agent.AgentPlan,
    feedback: String?,
    stepResults: Map<Int, String>,
    isTaskRunning: Boolean,
    accessibilityReady: Boolean,
    onExecute: (Int, com.anon.sky.agent.AgentStep) -> Unit,
    onCancel: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF14243A))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("GÖREV ONAYI", color = Color(0xFF83BFFF), fontSize = 11.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
            Text("AI tarafından önerilen adımlar. Her adım ayrı ayrı senin onayınla çalışır.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            plan.steps.forEachIndexed { index, step ->
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("${index + 1}. ${step.action} · ${step.description}",
                        color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text("Hedef: ${step.target.ifBlank { "Belirtilmedi" }} · Risk: ${step.risk}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                    Button(
                        onClick = { onExecute(index, step) },
                        enabled = !isTaskRunning && !stepResults.containsKey(index) && (
                            step.action == com.anon.sky.agent.AgentAction.WAIT ||
                            (accessibilityReady && step.action in setOf(
                                com.anon.sky.agent.AgentAction.INSPECT_SCREEN,
                                com.anon.sky.agent.AgentAction.TAP,
                                com.anon.sky.agent.AgentAction.SCROLL,
                                com.anon.sky.agent.AgentAction.OPEN_APP,
                                com.anon.sky.agent.AgentAction.TYPE_TEXT
                            ))
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            when (step.action) {
                                com.anon.sky.agent.AgentAction.TAP -> "Bu dokunma adımını onayla"
                                com.anon.sky.agent.AgentAction.SCROLL -> "Bu kaydırma adımını onayla"
                                com.anon.sky.agent.AgentAction.INSPECT_SCREEN -> "Ekran analizini onayla"
                                com.anon.sky.agent.AgentAction.OPEN_APP -> "Uygulama açmayı onayla"
                                com.anon.sky.agent.AgentAction.TYPE_TEXT -> "Odaklı alana metin yazmayı onayla"
                                com.anon.sky.agent.AgentAction.WAIT -> "Beklemeyi onayla"
                                else -> "Bu işlem desteklenmiyor"
                            }
                        )
                    }
                }
                stepResults[index]?.let { result ->
                    Text("SONUÇ: $result", color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp)
                }
                if (index != plan.steps.lastIndex) HorizontalDivider(color = Color(0xFF29415E))
            }
            OutlinedButton(onClick = onCancel, enabled = true, modifier = Modifier.fillMaxWidth()) {
                Text("Görevi iptal et")
            }
            feedback?.let {
                Text(it, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp)
            }
            if (!accessibilityReady) {
                Text("İşlem için Android Erişilebilirlik iznini etkinleştirmen ve servisin bağlanması gerekir.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
            }
            Text("Her adım ayrı onay ister. Metin yalnızca senin odakladığın parola olmayan alana yazılır. Açma/yazma sonrası ekran yeniden incelenir; bu inceleme kesin başarı kanıtı değildir.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
    }
}

@Composable
private fun VoiceAgentCard(
    isListening: Boolean,
    isThinking: Boolean,
    status: String,
    language: String?,
    recognizedText: String?,
    aiReply: String?,
    planSummary: String?,
    onMicClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF10213A))
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("MULTILINGUAL VOICE AGENT", color = Color(0xFF83BFFF), fontSize = 11.sp,
                fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
            Surface(
                shape = RoundedCornerShape(50),
                color = if (isListening) Color(0xFF174B78) else Color(0xFF142D4B)
            ) {
                Icon(Icons.Outlined.Hub, contentDescription = "Sesli ajan",
                    tint = Color(0xFF55B9FF), modifier = Modifier.padding(22.dp).size(42.dp))
            }
            Text(
                when {
                    isListening -> "Listening..."
                    isThinking -> "Thinking..."
                    else -> "Give a voice command"
                },
                fontSize = 19.sp, fontWeight = FontWeight.Bold
            )
            Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            Text("Detected language: ${language ?: "Automatic detection"}", color = Color(0xFF83BFFF), fontSize = 11.sp)
            recognizedText?.let {
                Surface(modifier = Modifier.fillMaxWidth(), color = Color(0xFF0B1728),
                    shape = RoundedCornerShape(12.dp)) {
                    Text("RECOGNIZED SPEECH\n$it", modifier = Modifier.padding(12.dp),
                        color = Color(0xFFD8E9FA), fontSize = 13.sp)
                }
            }
            aiReply?.let { reply ->
                Surface(modifier = Modifier.fillMaxWidth(), color = Color(0xFF0B1728),
                    shape = RoundedCornerShape(12.dp)) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("ANON SKY", color = Color(0xFF83BFFF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(reply, color = Color(0xFFD8E9FA), fontSize = 13.sp, lineHeight = 18.sp)
                        planSummary?.let { plan ->
                            HorizontalDivider(color = Color(0xFF233B58))
                            Text("PROPOSED PLAN\n$plan", color = Color(0xFFB8D7F5), fontSize = 11.sp, lineHeight = 16.sp)
                        }
                    }
                }
            }
            Button(onClick = onMicClick, enabled = !isThinking, modifier = Modifier.fillMaxWidth()) {
                Text(if (isListening) "Stop listening" else "Tap microphone and speak")
            }
            Text("AI reasoning uses your selected provider and your own API Key. Proposed device actions are displayed for review and are not executed yet.",
                color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp, lineHeight = 16.sp)
        }
    }
}

@Composable
private fun CoreStatusCard(aiConfigured: Boolean, providerName: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF10213A))
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "AI CORE",
                color = Color(0xFF83BFFF),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp
            )
            Text(
                if (aiConfigured) "$providerName key saved" else "API Key required",
                fontSize = 22.sp, fontWeight = FontWeight.Bold
            )
            Text(
                if (aiConfigured) "Selected provider is ready for a live connection test."
                else "Open Settings, choose Gemini, OpenAI or Grok, and save your own API Key.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp
            )
            Surface(
                color = Color(0xFF123C62),
                shape = RoundedCornerShape(50)
            ) {
                Text(
                    "MULTI-PROVIDER AI CORE  ·  BYOK",
                    color = Color(0xFF9DD4FF),
                    fontSize = 10.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }
    }
}

@Composable
private fun CapabilityCard(
    title: String,
    description: String,
    status: String,
    icon: @Composable () -> Unit,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    color = Color(0xFF102B50),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.padding(10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CompositionLocalProvider(LocalContentColor provides Color(0xFF38B8FF)) {
                            icon()
                        }
                    }
                }
                Column(
                    modifier = Modifier.padding(start = 12.dp).weight(1f)
                ) {
                    Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(status, color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp)
                }
            }
            Text(
                description,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp
            )
            OutlinedButton(
                onClick = onAction,
                enabled = actionEnabled,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun EmptyState(title: String, detail: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
    }
}


@Composable
private fun ProviderSettingsScreen(
    selectedProvider: AIProvider,
    apiKeyInput: String,
    status: String,
    hasSavedKey: Boolean,
    isTesting: Boolean,
    onSelectProvider: (AIProvider) -> Unit,
    onKeyChange: (String) -> Unit,
    onSave: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("AI PROVIDER SETTINGS", color = MaterialTheme.colorScheme.secondary,
            fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
        Text("Kendi AI anahtarını kullan", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text("Gemini, OpenAI veya Grok sağlayıcısını seç. Her sağlayıcının anahtarı ayrı saklanır ve istediğin zaman geçiş yapabilirsin.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 19.sp)
        AIProvider.entries.forEach { provider ->
            OutlinedButton(
                onClick = { onSelectProvider(provider) },
                modifier = Modifier.fillMaxWidth(),
                enabled = !isTesting
            ) {
                Text(
                    text = (if (selectedProvider == provider) "●  " else "○  ") +
                        provider.title + "  ·  " + provider.defaultModel
                )
            }
        }
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("${selectedProvider.title} API KEY", fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = onKeyChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("API Key") },
                    placeholder = { Text(selectedProvider.keyHint) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                )
                Button(onClick = onSave, enabled = apiKeyInput.isNotBlank() && !isTesting,
                    modifier = Modifier.fillMaxWidth()) {
                    Text("Kaydet")
                }
                OutlinedButton(onClick = onTest, enabled = hasSavedKey && !isTesting,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(if (isTesting) "Test ediliyor..." else "Bağlantıyı test et")
                }
                if (hasSavedKey) {
                    OutlinedButton(onClick = onDelete, enabled = !isTesting,
                        modifier = Modifier.fillMaxWidth()) {
                        Text("Bu sağlayıcının anahtarını sil")
                    }
                }
                Text(status, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp)
            }
        }
        Text(
            "Anahtar bu telefonda Android Keystore ile şifrelenerek saklanır. API kullanımı seçtiğin sağlayıcının hesabına yazılır ve ücret doğurabilir. Cihazındaki kötü amaçlı yazılımlar veya root erişimi, uygulama çalışırken anahtarı ele geçirme riski taşıyabilir.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp,
            lineHeight = 16.sp
        )
    }
}
