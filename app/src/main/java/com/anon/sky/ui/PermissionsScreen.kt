package com.anon.sky.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.anon.sky.device.AccessibilityRuntime
import com.anon.sky.device.RootEngine
import com.anon.sky.device.ScreenCaptureService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Sistem İzinleri" panel: every permission shows its real, live state. */
@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var connected by remember { mutableStateOf(AccessibilityRuntime.isConnected) }
    var visionActive by remember { mutableStateOf(AccessibilityRuntime.isVisionActive) }
    var visionStatus by remember { mutableStateOf("") }
    var visionRequestedAt by remember { mutableStateOf(0L) }
    var micGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var notifGranted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }
    var rootStatus by remember { mutableStateOf("Kontrol ediliyor…") }
    var rootBusy by remember { mutableStateOf(false) }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micGranted = it }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifGranted = it }
    val captureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            runCatching { ScreenCaptureService.start(context, result.resultCode, data) }
                .onSuccess {
                    visionStatus = "Ekran paylaşımı açılıyor…"
                    visionRequestedAt = System.currentTimeMillis()
                }
                .onFailure { visionStatus = "Başlatılamadı: ${it.message?.take(80)}" }
        } else {
            visionStatus = "Ekran paylaşımı izni verilmedi."
        }
    }

    suspend fun checkRoot() {
        rootBusy = true
        rootStatus = "Kontrol ediliyor…"
        val available = withContext(Dispatchers.IO) { RootEngine.isAvailable(refresh = true) }
        rootStatus = if (available) "Root erişimi var (su çalışıyor)." else "Root erişimi yok — erişilebilirlik ve SAF modu kullanılıyor."
        rootBusy = false
    }

    LaunchedEffect(Unit) {
        checkRoot()
        while (true) {
            connected = AccessibilityRuntime.isConnected
            val active = AccessibilityRuntime.isVisionActive
            visionActive = active
            micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (Build.VERSION.SDK_INT >= 33) {
                notifGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            }
            if (visionStatus.startsWith("Ekran paylaşımı açılıyor")) {
                if (active) {
                    visionStatus = "Ekran paylaşımı açık."
                    visionRequestedAt = 0L
                } else if (visionRequestedAt > 0L && System.currentTimeMillis() - visionRequestedAt > 4_000L) {
                    visionStatus = "Ekran paylaşımı başlatılamadı. İzni yeniden vermeyi dene."
                    visionRequestedAt = 0L
                }
            } else if (visionStatus == "Kapatılıyor…" && !active) {
                visionStatus = "Ekran paylaşımı kapalı."
            }
            delay(700L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ScreenHeader("Sistem İzinleri", "Gerçek izin ve servis durumları", onBack)

        SkyCard {
            Overline("ERİŞİLEBİLİRLİK SERVİSİ")
            Text(
                if (connected) "Bağlı · ORBIT ekranı okuyabilir ve dokunabilir." else "Bağlı değil.",
                color = if (connected) SkyGreen else SkyAmber,
                fontSize = 13.sp
            )
            OutlinedButton(onClick = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { Text("Erişilebilirlik Ayarları") }
            Text(
                "Sistem Ayarları → Erişilebilirlik → ANON SKY anahtarını aç. Servis kapatılırsa ORBIT çalışmaz.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        SkyCard {
            Overline("MİKROFON")
            Text(
                if (micGranted) "İzin verildi." else "İzin verilmedi.",
                color = if (micGranted) SkyGreen else SkyAmber,
                fontSize = 13.sp
            )
            if (!micGranted) {
                OutlinedButton(onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Mikrofon İzni Ver") }
            }
            Text("Sesli komutlar için gerekir. Yüzen menüdeki Mikrofon Aç/Kapat ile dinleme ayrıca kontrol edilir.", color = SkyMuted, fontSize = 12.sp, lineHeight = 18.sp)
        }

        if (Build.VERSION.SDK_INT >= 33) {
            SkyCard {
                Overline("BİLDİRİM")
                Text(
                    if (notifGranted) "İzin verildi." else "İzin verilmedi.",
                    color = if (notifGranted) SkyGreen else SkyAmber,
                    fontSize = 13.sp
                )
                if (!notifGranted) {
                    OutlinedButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Bildirim İzni Ver") }
                }
                Text("Ekran paylaşımı sırasında görünen bildirim için kullanılır.", color = SkyMuted, fontSize = 12.sp)
            }
        }

        SkyCard {
            Overline("EKRAN PAYLAŞIMI (İSTEĞE BAĞLI)")
            Text(
                if (visionActive) "Açık · ekran kareleri yalnızca AI isteği için kullanılır." else "Kapalı.",
                color = if (visionActive) SkyGreen else SkyMuted,
                fontSize = 13.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!visionActive) {
                    Button(onClick = {
                        runCatching {
                            val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            captureLauncher.launch(manager.createScreenCaptureIntent())
                        }.onFailure { visionStatus = "Açılamadı: ${it.message?.take(80)}" }
                    }) { Text("Ekran Paylaşımını Başlat") }
                } else {
                    OutlinedButton(onClick = {
                        ScreenCaptureService.stop(context)
                        visionRequestedAt = 0L
                        visionStatus = "Kapatılıyor…"
                    }) { Text("Kapat") }
                }
            }
            if (visionStatus.isNotBlank()) {
                Text(visionStatus, color = SkyCyan, fontSize = 12.sp)
            }
            Text(
                "Açıkken her adımda cihaz içi OCR (ML Kit, Play Hizmetleri) ekrandaki yazıları okur; Gemini ve OpenAI ayrıca görsel kareyi görür. Grok görsel kullanmaz, OCR metnini kullanır. Kayıt yapılmaz. Play Hizmetleri yoksa OCR sessizce atlanır.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        SkyCard {
            Overline("ROOT")
            Text(
                rootStatus,
                color = if (rootStatus.startsWith("Root erişimi var")) SkyGreen else SkyMuted,
                fontSize = 13.sp
            )
            OutlinedButton(enabled = !rootBusy, onClick = { scope.launch { checkRoot() } }) {
                Text(if (rootBusy) "Kontrol ediliyor…" else "Yeniden Kontrol Et")
            }
            Text(
                "Root yalnızca cihazda gerçekten su çalışıyorsa kullanılır. Root yoksa ajan erişilebilirlik ve kullanıcı klasörüyle çalışır; root varmış gibi gösterilmez.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        SkyCard {
            Overline("CİHAZ")
            Text(
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}",
                color = SkyText,
                fontSize = 13.sp
            )
            Text("ANON SKY v1.1.1", color = SkyMuted, fontSize = 12.sp)
        }
    }
}
