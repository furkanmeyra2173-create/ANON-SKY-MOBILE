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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.anon.sky.core.ChatMessage
import com.anon.sky.core.ChatRole
import com.anon.sky.core.MicrophoneState
import com.anon.sky.core.isArmed
import com.anon.sky.core.label
import com.anon.sky.device.AccessibilityRuntime
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val keyStore = remember { SecureKeyStore(context) }
    val brain = remember { MultiProviderBrain(context, keyStore) }
    remember { AccessibilityRuntime.ensureConversation(context); true }

    var provider by remember { mutableStateOf(brain.selectedProvider()) }
    var aiConfigured by remember { mutableStateOf(brain.hasKey(provider)) }
    var serviceConnected by remember { mutableStateOf(AccessibilityRuntime.isConnected) }
    var visionActive by remember { mutableStateOf(AccessibilityRuntime.isVisionActive) }
    val orbitVisible by AccessibilityRuntime.orbitVisible.collectAsState()
    val liveTask by AccessibilityRuntime.taskState.collectAsState()
    val micState by AccessibilityRuntime.microphoneState.collectAsState()
    val micDetail by AccessibilityRuntime.microphoneDetail.collectAsState()
    val messages by AccessibilityRuntime.messages.collectAsState()
    val streaming by AccessibilityRuntime.streamingReply.collectAsState()

    var status by remember { mutableStateOf("Bir görev yaz veya mikrofonu açıp konuş.") }
    var commandText by remember { mutableStateOf("") }
    val scrollState = rememberScrollState()

    val submitCommand: (String, String?) -> Unit = { text, _ ->
        val clean = text.trim()
        if (clean.isNotBlank()) {
            AccessibilityRuntime.appendMessage(ChatRole.USER, clean)
            if (AccessibilityRuntime.isConnected) {
                val accepted = AccessibilityRuntime.submitVoiceTask(clean, null)
                if (!accepted) {
                    AccessibilityRuntime.appendMessage(ChatRole.ASSISTANT, "Görev servise iletilemedi. Erişilebilirlik servisini kapatıp yeniden aç.")
                }
            } else {
                AccessibilityRuntime.appendMessage(
                    ChatRole.ASSISTANT,
                    "Önce ORBIT erişilebilirlik servisini etkinleştir. Sistem İzinleri ekranından açabilirsin."
                )
            }
        }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            val ok = AccessibilityRuntime.setMicrophoneEnabled(true)
            status = if (ok) "Mikrofon açıldı. Dinliyorum." else "Mikrofon açılamadı."
        } else {
            status = "Mikrofon izni verilmedi."
        }
    }

    val toggleMic: () -> Unit = {
        when {
            !serviceConnected -> {
                status = "Erişilebilirlik servisi kapalı. Sistem İzinleri ekranından aç."
            }
            micState.isArmed -> {
                AccessibilityRuntime.setMicrophoneEnabled(false)
                status = "Mikrofon kapatıldı."
            }
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> {
                val ok = AccessibilityRuntime.setMicrophoneEnabled(true)
                status = if (ok) "Mikrofon açıldı. Dinliyorum." else "Mikrofon açılamadı."
            }
            else -> micPermission.launch(Manifest.permission.RECORD_AUDIO)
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

    LaunchedEffect(messages.size, streaming) {
        delay(60L)
        runCatching { scrollState.scrollTo(scrollState.maxValue) }
    }

    val coreActive = serviceConnected && orbitVisible
    val pausedTask = liveTask?.takeIf { it.paused && !it.running }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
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
                color = if (serviceConnected) SkyText else SkyMuted
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusPill(
                text = if (aiConfigured) "AI: ${provider.title}" else "AI: Anahtar yok",
                color = if (aiConfigured) SkyText else SkyMuted,
                modifier = Modifier.clickable { onOpen("ai") }
            )
            StatusPill(
                text = if (visionActive) "Ekran: Açık" else "Ekran: Kapalı",
                color = if (visionActive) SkyText else SkyMuted,
                modifier = Modifier.clickable { onOpen("permissions") }
            )
        }

        // Center: the single round ORBIT CORE button (real floating-overlay toggle).
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            contentAlignment = Alignment.Center
        ) {
            if (coreActive) {
                val transition = rememberInfiniteTransition(label = "core_pulse")
                val pulse by transition.animateFloat(
                    initialValue = 1f,
                    targetValue = 1.12f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse
                    ),
                    label = "pulse_scale"
                )
                Box(
                    modifier = Modifier
                        .size((168f * pulse).dp)
                        .clip(CircleShape)
                        .border(1.dp, SkyText.copy(alpha = 0.35f), CircleShape)
                )
            }
            Box(
                modifier = Modifier
                    .size(168.dp)
                    .clip(CircleShape)
                    .background(
                        brush = if (coreActive) {
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF2E2E2E), Color(0xFF141414), Color(0xFF050505))
                            )
                        } else {
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF1C1C1C), Color(0xFF0A0A0A))
                            )
                        }
                    )
                    .border(
                        width = if (coreActive) 2.dp else 1.dp,
                        color = if (coreActive) SkyText else SkyBorder,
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
                        color = if (coreActive) SkyMuted else SkyDim,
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
                        color = if (coreActive) SkyText else SkyMuted,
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
                        color = if (coreActive) SkyMuted else SkyDim,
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

        // Recovery card for a paused or crash-checkpointed task (no numbered plan).
        if (pausedTask != null) {
            SkyCard {
                Overline("YARIM KALAN GÖREV")
                Text(pausedTask.task.take(140), color = SkyText, fontSize = 13.sp, lineHeight = 19.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val ok = AccessibilityRuntime.resumeTask()
                        status = if (ok) "Göreve devam ediliyor." else "Görev devam ettirilemedi."
                    }) { Text("Devam Et") }
                    TextButton(onClick = {
                        AccessibilityRuntime.cancelTask()
                    }) { Text("Vazgeç", color = SkyMuted) }
                }
            }
        }

        // Chat interface: user messages right, assistant messages left, local history.
        Overline("SOHBET")
        if (messages.isEmpty() && streaming == null) {
            Text(
                "Henüz mesaj yok. Bir görev yaz veya mikrofonu açıp konuş.",
                color = SkyDim,
                fontSize = 12.sp
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                messages.takeLast(60).forEach { message -> ChatBubble(message) }
                streaming?.let { live -> StreamingBubble(live) }
            }
        }

        // Written command input + persistent microphone toggle.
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
                    onClick = toggleMic,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (micState.isArmed) "Mikrofon: Açık" else "Mikrofonu Aç")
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
            Text(
                text = "Mikrofon: ${micState.label()}",
                color = if (micState == MicrophoneState.ERROR) SkyText else SkyMuted,
                fontSize = 11.sp
            )
            if (micDetail.isNotBlank() && (micState == MicrophoneState.ERROR || micState == MicrophoneState.INTERRUPTED)) {
                Text(micDetail, color = SkyMuted, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }

        // Bottom menu: exactly the five entries from the specification.
        Overline("MENÜ")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MenuTile(Icons.Outlined.Settings, "Ayarlar", "ORBIT görünümü, sohbet ve uygulama bilgisi") { onOpen("settings") }
            MenuTile(Icons.Outlined.Star, "AI Ayarları", "Gemini · OpenAI · Grok, API anahtarları ve model") { onOpen("ai") }
            MenuTile(Icons.Outlined.Share, "Bağlantılar", "GitHub hesabı ve çalışma klasörü") { onOpen("connections") }
            MenuTile(Icons.Outlined.List, "Görev Geçmişi", "Adım adım görev kayıtları (cihazda)") { onOpen("history") }
            MenuTile(Icons.Outlined.Lock, "Sistem İzinleri", "Erişilebilirlik, mikrofon, ekran paylaşımı, root") { onOpen("permissions") }
        }
        Spacer(Modifier.height(6.dp))
    }
}

/** User messages appear on the right; assistant messages appear on the left. */
@Composable
private fun ChatBubble(message: ChatMessage) {
    when (message.role) {
        ChatRole.USER -> Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Text(
                text = message.text,
                color = SkyText,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp))
                    .background(SkySurfaceHigh)
                    .border(1.dp, SkyBorder, RoundedCornerShape(18.dp, 18.dp, 6.dp, 18.dp))
                    .padding(horizontal = 13.dp, vertical = 10.dp)
            )
        }
        ChatRole.ASSISTANT -> Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 310.dp)
                    .clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp))
                    .background(SkySurfaceLow)
                    .border(1.dp, SkyBorder, RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp))
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("ANON SKY", color = SkyDim, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                Text(message.text, color = SkyText, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
        ChatRole.SYSTEM -> Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            Text(
                text = message.text,
                color = SkyDim,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
        }
    }
}

/** Streaming assistant bubble with the real live status of the running task. */
@Composable
private fun StreamingBubble(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp))
                .background(SkySurfaceLow)
                .border(1.dp, SkyBorder, RoundedCornerShape(18.dp, 18.dp, 18.dp, 6.dp))
                .padding(horizontal = 13.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text("ANON SKY · CANLI", color = SkyDim, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            Text(text, color = SkyMuted, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}
