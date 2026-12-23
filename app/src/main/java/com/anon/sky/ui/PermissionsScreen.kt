package com.anon.sky.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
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
import androidx.compose.runtime.collectAsState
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
import com.anon.sky.core.label
import com.anon.sky.device.AccessibilityRuntime
import com.anon.sky.device.RootEngine
import com.anon.sky.device.ScreenCaptureService
import com.anon.sky.files.StorageTree
import com.anon.sky.files.WorkspaceStore
import com.anon.sky.files.openAllFilesAccessSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Sistem İzinleri" panel: every permission shows its real, live state. */
@Composable
fun PermissionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val workspace = remember { WorkspaceStore(context) }

    var connected by remember { mutableStateOf(AccessibilityRuntime.isConnected) }
    val orbitVisible by AccessibilityRuntime.orbitVisible.collectAsState()
    val micState by AccessibilityRuntime.microphoneState.collectAsState()
    val micSessionDetail by AccessibilityRuntime.microphoneDetail.collectAsState()
    var orbitStatus by remember { mutableStateOf("") }
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var visionActive by remember { mutableStateOf(AccessibilityRuntime.isVisionActive) }
    var visionStatus by remember { mutableStateOf("") }
    var visionRequestedAt by remember { mutableStateOf(0L) }
    var micGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
    }
    var notifGranted by remember {
        mutableStateOf(Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
    }
    var hasShared by remember { mutableStateOf(workspace.hasSharedAccess()) }
    var trees by remember { mutableStateOf(workspace.trees()) }
    var storageStatus by remember { mutableStateOf("") }
    var rootStatus by remember { mutableStateOf("Kontrol ediliyor…") }
    var rootBusy by remember { mutableStateOf(false) }

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micGranted = it }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notifGranted = it }
    val legacyStorageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val granted = result[Manifest.permission.WRITE_EXTERNAL_STORAGE] == true
        hasShared = workspace.hasSharedAccess()
        storageStatus = if (granted) "Depolama izni verildi." else "Depolama izni verilmedi."
    }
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
        rootStatus = if (available) "Root erişimi var (su çalışıyor)." else "Root erişimi yok — erişilebilirlik ve depolama modu kullanılıyor."
        rootBusy = false
    }

    LaunchedEffect(Unit) {
        checkRoot()
        while (true) {
            connected = AccessibilityRuntime.isConnected
            AccessibilityRuntime.syncOrbitState()
            val active = AccessibilityRuntime.isVisionActive
            visionActive = active
            micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (Build.VERSION.SDK_INT >= 33) {
                notifGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            }
            canDrawOverlays = Settings.canDrawOverlays(context)
            hasShared = withContext(Dispatchers.IO) { workspace.hasSharedAccess() }
            trees = withContext(Dispatchers.IO) { workspace.trees() }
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
            delay(800L)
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
                color = if (connected) SkyOk else SkyWarn,
                fontSize = 13.sp
            )
            OutlinedButton(onClick = {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { Text("Erişilebilirlik Ayarları") }
            Text(
                "Sistem Ayarları → Erişilebilirlik → ANON SKY anahtarını aç. Servis kapatılırsa ORBIT çalışmaz ve yüzen düğme kaybolur. Uygulama arka plandayken servis çalışmaya devam eder.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        SkyCard {
            Overline("ORBIT YÜZEN DÜĞME")
            Text(
                when {
                    !connected -> "Erişilebilirlik servisi kapalı. Servis açılmadan yüzen düğme başlatılamaz."
                    orbitVisible -> "Açık · düğme diğer uygulamaların üzerinde görünüyor."
                    else -> "Kapalı · ana ekrandaki ORBIT CORE düğmesiyle aç."
                },
                color = when {
                    !connected -> SkyWarn
                    orbitVisible -> SkyOk
                    else -> SkyMuted
                },
                fontSize = 13.sp
            )
            Text(
                "Yedek katman izni (Diğer uygulamaların üzerinde göster): " +
                    if (canDrawOverlays) "verildi." else "yok. Birincil yöntem erişilebilirlik katmanı olduğu için zorunlu değildir; üretici bu katmanı engellerse gerekir.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (!AccessibilityRuntime.isConnected) {
                        orbitStatus = "Erişilebilirlik servisi bağlı değil. Önce servisi aç."
                    } else {
                        val next = !orbitVisible
                        val ok = AccessibilityRuntime.setOrbitVisible(next)
                        orbitStatus = when {
                            ok && next -> "Yüzen düğme açıldı; diğer uygulamalarda da görünür."
                            ok -> "Yüzen düğme kapatıldı."
                            next -> "Başlatılamadı: " + (AccessibilityRuntime.orbitFailureReason() ?: "bilinmeyen katman hatası")
                            else -> "Kapatılamadı."
                        }
                    }
                }) { Text(if (orbitVisible) "Yüzen Düğmeyi Kapat" else "Yüzen Düğmeyi Aç") }
                if (!canDrawOverlays) {
                    OutlinedButton(onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                    Uri.parse("package:${context.packageName}")
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.onFailure { orbitStatus = "Katman izni ayarı açılamadı." }
                    }) { Text("Katman İzni Ver") }
                }
            }
            if (orbitStatus.isNotBlank()) {
                Text(orbitStatus, color = SkyAccent, fontSize = 12.sp)
            }
            Text(
                "Düğme TYPE_ACCESSIBILITY_OVERLAY katmanıyla eklenir; bu yüzden ayrı bir izin gerekmez. Eklenemezse ve katman izni verilmişse TYPE_APPLICATION_OVERLAY denenir. Parmakla taşınır, bırakınca en yakın ekran kenarına tutunur; saydamlığı Ayarlar ekranından veya düğme menüsünden değişir.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        SkyCard {
            Overline("ORTAK DEPOLAMA ERİŞİMİ")
            Text(
                when {
                    hasShared && Build.VERSION.SDK_INT >= 30 -> "Tüm dosyalara erişim açık."
                    hasShared -> "Depolama izni açık."
                    Build.VERSION.SDK_INT >= 30 -> "Tüm dosyalara erişim kapalı."
                    else -> "Depolama izni verilmedi."
                },
                color = if (hasShared) SkyOk else SkyWarn,
                fontSize = 13.sp
            )
            Text(
                if (hasShared) {
                    "Documents, Download, Pictures, Movies, Music, DCIM ve diğer ortak klasörlerin tamamı kullanılabilir. Ek kalıcı SAF klasörleri de geçerlidir."
                } else {
                    "Şu an yalnızca Bağlantılar ekranında eklediğin kalıcı SAF klasörleri kullanılabilir."
                },
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            if (!hasShared && Build.VERSION.SDK_INT >= 30) {
                Button(onClick = {
                    if (!openAllFilesAccessSettings(context)) {
                        storageStatus = "Ayar ekranı açılamadı. Sistem Ayarları → Uygulamalar → ANON SKY → Kullanılabilir tüm dosyalar yolunu kullan."
                    }
                }) { Text("Tüm Dosyalara Erişim İzni Ver") }
            }
            if (!hasShared && Build.VERSION.SDK_INT <= 29) {
                Button(onClick = {
                    legacyStorageLauncher.launch(
                        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    )
                }) { Text("Depolama İzni Ver") }
            }
            val availableTrees = trees.filter(StorageTree::available)
            Text(
                "Kalıcı SAF klasörleri: " + if (availableTrees.isEmpty()) "yok (Bağlantılar ekranından ekleyebilirsin)"
                else availableTrees.joinToString(", ") { it.alias },
                color = SkyText,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            if (storageStatus.isNotBlank()) {
                Text(storageStatus, color = SkyAccent, fontSize = 12.sp)
            }
            Text(
                "Android 11–16'da bu izin özel uygulama erişimidir: Ayarlar'da 'Kullanılabilir tüm dosyalar' anahtarıdır ve Environment.isExternalStorageManager() ile denetlenir. Google Play bu izni kısıtlar; doğrudan kurulan APK'da kullanıcı sistem ayarından verir. Android/data, Android/obb ve Android/sandbox korumalı uygulama verileridir; uygulama bu alanlara erişmez.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        SkyCard {
            Overline("MİKROFON")
            Text(
                if (micGranted) "İzin verildi." else "İzin verilmedi.",
                color = if (micGranted) SkyOk else SkyWarn,
                fontSize = 13.sp
            )
            if (!micGranted) {
                OutlinedButton(onClick = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) }) { Text("Mikrofon İzni Ver") }
            }
            Text(
                "Mikrofon oturumu: ${micState.label()}. Oturum görevden bağımsızdır; görev bitince kapanmaz, yalnızca Mikrofon Aç/Kapat ile veya izin kaldırılınca kapanır.",
                color = SkyText,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            if (micSessionDetail.isNotBlank()) {
                Text(micSessionDetail, color = SkyMuted, fontSize = 12.sp, lineHeight = 18.sp)
            }
            Text("Sesli komutlar için gerekir. Mikrofon dinlemeye başladığında Android'in durum göstergesi görünür; gizli kayıt yapılmaz.", color = SkyMuted, fontSize = 12.sp, lineHeight = 18.sp)
        }

        if (Build.VERSION.SDK_INT >= 33) {
            SkyCard {
                Overline("BİLDİRİM")
                Text(
                    if (notifGranted) "İzin verildi." else "İzin verilmedi.",
                    color = if (notifGranted) SkyOk else SkyWarn,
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
                color = if (visionActive) SkyOk else SkyMuted,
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
                Text(visionStatus, color = SkyAccent, fontSize = 12.sp)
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
                color = if (rootStatus.startsWith("Root erişimi var")) SkyOk else SkyMuted,
                fontSize = 13.sp
            )
            OutlinedButton(enabled = !rootBusy, onClick = { scope.launch { checkRoot() } }) {
                Text(if (rootBusy) "Kontrol ediliyor…" else "Yeniden Kontrol Et")
            }
            Text(
                "Root yalnızca cihazda gerçekten su çalışıyorsa kullanılır. Root yoksa ajan erişilebilirlik ve depolama erişimiyle çalışır; root varmış gibi gösterilmez.",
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
            Text("ANON SKY v1.3.0", color = SkyMuted, fontSize = 12.sp)
        }
    }
}
