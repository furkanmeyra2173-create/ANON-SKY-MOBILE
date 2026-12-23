package com.anon.sky.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.anon.sky.ai.MultiProviderBrain
import com.anon.sky.ai.SecureKeyStore
import com.anon.sky.device.AccessibilityRuntime
import com.anon.sky.voice.VoiceAgentController
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val keyStore = remember { SecureKeyStore(context) }
    val brain = remember { MultiProviderBrain(context, keyStore) }

    var provider by remember { mutableStateOf(brain.selectedProvider()) }
    var aiConfigured by remember { mutableStateOf(brain.hasKey(provider)) }
    var serviceConnected by remember { mutableStateOf(AccessibilityRuntime.isConnected) }
    var visionActive by remember { mutableStateOf(AccessibilityRuntime.isVisionActive) }
    val orbitVisible by AccessibilityRuntime.orbitVisible.collectAsState()
    val liveTask by AccessibilityRuntime.taskState.collectAsState()

    var isListening by remember { mutableStateOf(false) }
    var partial by remember { mutableStateOf<String?>(null) }
    var heard by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("Bir görev yaz veya sesli komut kullan.") }
    var reply by remember { mutableStateOf<String?>(null) }
    var commandText by remember { mutableStateOf("") }

    val submitCommand: (String, String?) -> Unit = { text, language ->
        val clean = text.trim()
        if (clean.isNotBlank()) {
            heard = clean
            partial = null
            if (AccessibilityRuntime.isConnected) {
                val accepted = AccessibilityRuntime.submitVoiceTask(clean, language)
                reply = if (accepted) "Görev ORBIT'e gönderildi. İlerlemeyi ekran panelinden izle." else "Görev servise iletilemedi. Erişilebilirlik servisini kapatıp yeniden aç."
                status = if (accepted) "Otonom görev başlatıldı" else "Görev başlatılamadı"
            } else {
                reply = "Önce ORBIT erişilebilirlik servisini etkinleştir."
                status = "Servis bağlı değil"
            }
        }
    }

    val voiceController = remember {
        VoiceAgentController(
            context = context,
            onListeningChanged = { listening -> isListening = listening },
            onPartialResult = { partial = it },
            onFinalResult = { text, language ->
                partial = null
                heard = text
                submitCommand(text, language)
            },
            onLanguageDetected = { },
            onError = { message ->
                partial = null
                isListening = false
                status = message
            }
        )
    }
    DisposableEffect(voiceController) {
        onDispose { voiceController.destroy() }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voiceController.startListening() else status = "Mikrofon izni verilmedi."
    }
    val startMic: () -> Unit = {
        if (isListening) {
            voiceController.stopListening()
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voiceController.startListening()
        } else {
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                provider = brain.selectedProvider()
                aiConfigured = brain.hasKey(provider)
                serviceConnected = AccessibilityRuntime.isConnected
                visionActive = AccessibilityRuntime.isVisionActive
                AccessibilityRuntime.syncOrbitState()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            serviceConnected = AccessibilityRuntime.isConnected
            visionActive = AccessibilityRuntime.isVisionActive
            AccessibilityRuntime.syncOrbitState()
            delay(700L)
        }
    }

    val coreActive = serviceConnected && orbitVisible
    val pausedTask = liveTask?.takeIf { it.paused && !it.running }
    val runningTask = liveTask?.takeIf { it.running }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Top: logo, app name, real service status.
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text("ANON SKY", color = SkyText, fontSize = 26.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                Overline("Full Computer Use")
            }
            StatusPill(
                text = if (serviceConnected) "SERVİS AKTİF" else "SERVİS KAPALI",
                color = if (serviceConnected) SkyGreen else SkyAmber
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusPill(
                text = if (aiConfigured) "AI: ${provider.title}" else "AI: Anahtar yok",
                color = if (aiConfigured) SkyCyan else SkyAmber,
                modifier = Modifier.clickable { onOpen("ai") }
            )
            StatusPill(
                text = if (visionActive) "Ekran: Açık" else "Ekran: Kapalı",
                color = if (visionActive) SkyCyan else SkyMuted,
                modifier = Modifier.clickable { onOpen("permissions") }
            )
        }

        // Center: the single round ORBIT CORE button (real floating-overlay toggle).
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            if (coreActive) {
                val transition = rememberInfiniteTransition(label = "core_pulse")
                val pulse by transition.animateFloat(
                    initialValue = 1f,
                    targetValue = 1.13f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "pulse_scale"
                )
                Box(
                    modifier = Modifier
                        .size((196f * pulse).dp)
                        .clip(CircleShape)
                        .border(1.dp, SkyCyan.copy(alpha = 0.35f), CircleShape)
                )
            }
            Box(
                modifier = Modifier
                    .size(196.dp)
                    .clip(CircleShape)
                    .background(
                        brush = if (coreActive) {
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF38B8FF), Color(0xFF168BFF), Color(0xFF0A2C52))
                            )
                        } else {
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF1A2A40), Color(0xFF101C2E))
                            )
                        }
                    )
                    .border(
                        width = 2.dp,
                        color = if (coreActive) SkyCyan else SkyBorder,
                        shape = CircleShape
                    )
                    .clickable {
                        when {
                            !serviceConnected -> {
                                status = "Erişilebilirlik servisi kapalı. Sistem İzinleri ekranından aç."
                                onOpen("permissions")
                            }
                            else -> {
                                val next = !orbitVisible
                                val ok = AccessibilityRuntime.setOrbitVisible(next)
                                if (next && !ok) {
                                    status = "Yüzen düğme başlatılamadı: " +
                                        (AccessibilityRuntime.orbitFailureReason() ?: "katman eklenemedi") +
                                        ". Sistem İzinleri ekranında erişilebilirlik ve katman iznini kontrol et."
                                    onOpen("permissions")
                                } else if (!ok) {
                                    status = "ORBIT yüzen düğmesi kapatılamadı. Erişilebilirlik servisini kontrol et."
                                } else {
                                    status = if (next) "ORBIT yüzen düğmesi açıldı." else "ORBIT yüzen düğmesi kapatıldı."
                                }
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        "ORBIT CORE",
                        color = if (coreActive) Color(0xFFE6F4FF) else SkyMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )
                    Text(
                        when {
                            !serviceConnected -> "PASİF"
                            coreActive -> "AKTİF"
                            else -> "PASİF"
                        },
                        color = if (coreActive) Color.White else SkyMuted,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.sp
                    )
                    Text(
                        when {
                            !serviceConnected -> "Servis kapalı · açmak için dokun"
                            coreActive -> "Yüzen düğme açık · kapatmak için dokun"
                            else -> "Yüzen düğme kapalı · açmak için dokun"
                        },
                        color = if (coreActive) Color(0xFFDDF0FF) else SkyMuted,
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 22.dp)
                    )
                }
            }
        }
        Text(
            text = status,
            color = SkyMuted,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )

        // Resume card for a paused or crash-checkpointed task.
        if (pausedTask != null) {
            SkyCard {
                Overline("YARIM KALAN GÖREV", color = SkyAmber)
                Text(pausedTask.task.take(140), color = SkyText, fontSize = 13.sp, lineHeight = 19.sp)
                if (pausedTask.step > 0) {
                    Text("Kalınan adım: ${pausedTask.step}/${pausedTask.maxSteps}", color = SkyMuted, fontSize = 11.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val ok = AccessibilityRuntime.resumeTask()
                        status = if (ok) "Göreve devam ediliyor." else "Görev devam ettirilemedi."
                    }) { Text("Devam Et") }
                    TextButton(onClick = {
                        val ok = AccessibilityRuntime.cancelTask()
                        status = if (ok) "Yarım kalan görev iptal edildi." else "Görev iptal edilemedi. Erişilebilirlik servisini kontrol et."
                    }) { Text("Vazgeç", color = SkyMuted) }
                }
            }
        }

        // Live running task summary.
        if (runningTask != null) {
            SkyCard {
                Overline("CANLI GÖREV · ADIM ${runningTask.step}/${runningTask.maxSteps}")
                Text(runningTask.headline.ifBlank { "Çalışıyor…" }, color = SkyText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                if (runningTask.detail.isNotBlank()) {
                    Text(runningTask.detail, color = SkyMuted, fontSize = 12.sp)
                }
                if (runningTask.listening) {
                    Text("Dinliyorum: ${runningTask.transcript.ifBlank { "…" }}", color = SkyCyan, fontSize = 12.sp)
                }
            }
        }

        // Written command input.
        SkyCard {
            Overline("GÖREV")
            OutlinedTextField(
                value = commandText,
                onValueChange = { commandText = it.take(1_500) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Görevi yaz… örn. Ayarlar'ı aç, pili kontrol et", color = SkyMuted) },
                maxLines = 4
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = startMic,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (isListening) "Dinliyorum…" else "Sesli Komut")
                }
                Button(
                    onClick = {
                        if (commandText.isBlank()) {
                            status = "Önce bir görev yaz."
                        } else {
                            submitCommand(commandText, null)
                            commandText = ""
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Gönder")
                }
            }
            partial?.let { Text("“$it”", color = SkyCyan, fontSize = 12.sp) }
            heard?.let { if (partial == null) Text("Duyulan: $it", color = SkyMuted, fontSize = 12.sp) }
        }

        reply?.let { text ->
            SkyCard {
                Overline("ORBIT")
                Text(text, color = SkyText, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }

        // Bottom menu: exactly the five entries from the specification.
        Overline("MENÜ")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MenuTile(Icons.Outlined.Settings, "Ayarlar", "ORBIT görünümü, ses testi, uygulama bilgisi") { onOpen("settings") }
            MenuTile(Icons.Outlined.Star, "AI Ayarları", "Gemini · OpenAI · Grok, API anahtarları ve model") { onOpen("ai") }
            MenuTile(Icons.Outlined.Share, "Bağlantılar", "GitHub hesabı ve çalışma klasörü") { onOpen("connections") }
            MenuTile(Icons.Outlined.List, "Görev Geçmişi", "Adım adım görev kayıtları (cihazda)") { onOpen("history") }
            MenuTile(Icons.Outlined.Lock, "Sistem İzinleri", "Erişilebilirlik, mikrofon, ekran paylaşımı, root") { onOpen("permissions") }
        }
        Spacer(Modifier.height(6.dp))
    }
}
