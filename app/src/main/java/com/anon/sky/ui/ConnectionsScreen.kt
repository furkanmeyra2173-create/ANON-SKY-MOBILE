package com.anon.sky.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anon.sky.ai.GitHubClient
import com.anon.sky.ai.SecureKeyStore
import com.anon.sky.files.StorageTree
import com.anon.sky.files.WorkspaceStore
import com.anon.sky.files.openAllFilesAccessSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Bağlantılar" panel: GitHub token and every storage source (shared storage + SAF folders). */
@Composable
fun ConnectionsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val keyStore = remember { SecureKeyStore(context) }
    val github = remember { GitHubClient(context, keyStore) }
    val workspace = remember { WorkspaceStore(context) }
    val scope = rememberCoroutineScope()

    var tokenInput by remember { mutableStateOf("") }
    var githubConnected by remember { mutableStateOf(github.isConfigured()) }
    var githubStatus by remember { mutableStateOf("") }
    var githubBusy by remember { mutableStateOf(false) }

    var sharedAccess by remember { mutableStateOf(workspace.hasSharedAccess()) }
    var trees by remember { mutableStateOf(workspace.trees()) }
    var storageStatus by remember { mutableStateOf("") }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            scope.launch {
                storageStatus = "Klasör ekleniyor…"
                val result = withContext(Dispatchers.IO) { workspace.addTree(uri) }
                result.onSuccess { storageStatus = it }
                    .onFailure { storageStatus = "Klasör eklenemedi: ${it.message?.take(160)}" }
                trees = withContext(Dispatchers.IO) { workspace.trees() }
                sharedAccess = withContext(Dispatchers.IO) { workspace.hasSharedAccess() }
            }
        }
    }

    val legacyStorageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val granted = result[Manifest.permission.WRITE_EXTERNAL_STORAGE] == true
        sharedAccess = workspace.hasSharedAccess()
        storageStatus = if (granted) "Depolama izni verildi." else "Depolama izni verilmedi."
    }

    LaunchedEffect(Unit) {
        while (true) {
            sharedAccess = withContext(Dispatchers.IO) { workspace.hasSharedAccess() }
            trees = withContext(Dispatchers.IO) { workspace.trees() }
            delay(1000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ScreenHeader("Bağlantılar", "GitHub hesabı ve depolama erişimi", onBack)

        SkyCard {
            Overline("GITHUB")
            Text(
                if (githubConnected) "Bağlı · token Android Keystore'da şifreli." else "Bağlı değil.",
                color = if (githubConnected) SkyGreen else SkyMuted,
                fontSize = 12.sp
            )
            OutlinedTextField(
                value = tokenInput,
                onValueChange = { tokenInput = it.trim().take(300) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("github_pat_… veya ghp_…", color = SkyMuted) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = tokenInput.isNotBlank(),
                    onClick = {
                        runCatching { keyStore.save(SecureKeyStore.GITHUB_TOKEN_SLOT, tokenInput) }
                            .onSuccess {
                                githubConnected = true
                                tokenInput = ""
                                githubStatus = "GitHub token kaydedildi."
                            }
                            .onFailure { githubStatus = "Kaydedilemedi: ${it.message?.take(80)}" }
                    }
                ) { Text("Kaydet") }
                OutlinedButton(
                    enabled = githubConnected && !githubBusy,
                    onClick = {
                        githubBusy = true
                        githubStatus = "Test ediliyor…"
                        scope.launch {
                            githubStatus = github.testConnection().fold(
                                onSuccess = { it },
                                onFailure = { "Başarısız: ${it.message?.take(120)}" }
                            )
                            githubBusy = false
                        }
                    }
                ) { Text("Test Et") }
                OutlinedButton(
                    enabled = githubConnected,
                    onClick = {
                        keyStore.delete(SecureKeyStore.GITHUB_TOKEN_SLOT)
                        githubConnected = false
                        githubStatus = "GitHub bağlantısı kaldırıldı."
                    }
                ) { Text("Kaldır") }
            }
            if (githubStatus.isNotBlank()) {
                Text(githubStatus, color = SkyCyan, fontSize = 12.sp)
            }
            InfoBox(
                "YETKİLER",
                "Fine-grained Personal Access Token önerilir: Contents (read/write), Pull requests (read/write), Actions (read/write), Metadata (read). " +
                    "Ajan bu bağlantıyla depoları listeler, dosya okur/yazar, commit atar, branch açar, pull request oluşturur ve Actions derlemesi tetikleyip sonucunu okur."
            )
        }

        SkyCard {
            Overline("DEPOLAMA ERİŞİMİ")
            Text(
                when {
                    sharedAccess && android.os.Build.VERSION.SDK_INT >= 30 -> "Tüm dosyalara erişim: AÇIK"
                    sharedAccess -> "Depolama izni: AÇIK"
                    android.os.Build.VERSION.SDK_INT >= 30 -> "Tüm dosyalara erişim: KAPALI"
                    else -> "Depolama izni: KAPALI"
                },
                color = if (sharedAccess) SkyGreen else SkyAmber,
                fontSize = 13.sp
            )
            Text(
                if (sharedAccess) {
                    "Ortak depolamanın tamamı kullanılabilir: Documents, Download, Pictures, Movies, Music, DCIM ve diğer paylaşılan klasörler. Ajan yolları köke göre yazar (ör. Documents/proje/index.html)."
                } else {
                    "Şu an yalnızca aşağıda eklediğin kalıcı SAF klasörleri kullanılabilir. Tüm ortak klasörler için tüm dosyalara erişim iznini aç."
                },
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!sharedAccess && android.os.Build.VERSION.SDK_INT >= 30) {
                    Button(onClick = {
                        if (!openAllFilesAccessSettings(context)) {
                            storageStatus = "Ayar ekranı açılamadı. Sistem Ayarları → Uygulamalar → ANON SKY → Kullanılabilir tüm dosyalar yolunu kullan."
                        }
                    }) { Text("Tüm Dosyalara Erişim Ayarları") }
                }
                if (!sharedAccess && android.os.Build.VERSION.SDK_INT <= 29) {
                    Button(onClick = {
                        legacyStorageLauncher.launch(
                            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        )
                    }) { Text("Depolama İzni Ver") }
                }
            }
            Text(
                "Tüm dosyalara erişim açıkken de istediğin klasörü SAF ile ekleyebilirsin. Bu izin Android 11–16'da sistem ayarındaki 'Kullanılabilir tüm dosyalar' anahtarıdır; Google Play dağıtımı bu izni kısıtlar, doğrudan kurulan APK'da kullanıcı verir. Android/data, Android/obb ve Android/sandbox korumalıdır ve engellenir.",
                color = SkyMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
        }

        SkyCard {
            Overline("KALICI KLASÖRLER (SAF)")
            if (trees.isEmpty()) {
                Text(
                    "Henüz klasör eklenmedi. 'Klasör Ekle' ile Documents, Download veya istediğin klasörü seç. Erişim cihaz yeniden başlasa da kalır.",
                    color = SkyMuted,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    trees.forEach { tree ->
                        TreeRow(
                            tree = tree,
                            onRemove = {
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) { workspace.removeTree(tree.alias) }
                                    storageStatus = result.getOrElse { "Kaldırılamadı: ${it.message?.take(120)}" }
                                    trees = withContext(Dispatchers.IO) { workspace.trees() }
                                }
                            }
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { folderPicker.launch(null) }) { Text("Klasör Ekle") }
                OutlinedButton(
                    enabled = trees.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { workspace.disconnect() }
                            trees = withContext(Dispatchers.IO) { workspace.trees() }
                            storageStatus = "Eklenen tüm SAF klasörleri kaldırıldı."
                        }
                    }
                ) { Text("Tümünü Kaldır") }
            }
            if (storageStatus.isNotBlank()) {
                Text(storageStatus, color = SkyCyan, fontSize = 12.sp)
            }
            InfoBox(
                "DOSYA MOTORU",
                "Ajan; oluşturma, okuma, düzenleme, kopyalama, taşıma, yeniden adlandırma, ZIP çıkarma ve silme işlemlerini bu depolama kaynaklarında yapar. Üzerine yazılan dosya yedeklenir; RESTORE_FILE ile geri alınır. Listeleme, okuma, yazma, kopyalama ve taşıma klasörler için de çalışır."
            )
        }

        SkyCard {
            Overline("DESTEKLENEN ORTAMLAR")
            Text(
                "• Ortak depolama: Documents, Download, Pictures, Movies, Music, DCIM ve diğer paylaşılan klasörler (tüm dosyalara erişim ile)\n" +
                    "• Kullanıcının eklediği kalıcı SAF klasörleri (birden fazla klasör)\n" +
                    "• Dosya yöneticileri: Google Files, Mi Dosya Yöneticisi, Solid Explorer, CX File Explorer, Total Commander, X-plore ve diğer uyumlu uygulamalar (erişilebilirlik ile genel arayüz etkileşimi)\n" +
                    "• Kod editörleri ve tarayıcılar (canlı, görünür kullanım)\n" +
                    "• GitHub depoları (token ile)\n" +
                    "• Root varsa: cihaz kabuğu, paket ve sistem komutları (yoksa erişilebilirlik kullanılır)\n" +
                    "• Android/data, Android/obb gibi korumalı uygulama verilerine erişilmez.",
                color = SkyText,
                fontSize = 12.sp,
                lineHeight = 19.sp
            )
        }
    }
}

@Composable
private fun TreeRow(tree: StorageTree, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(tree.alias, color = SkyText, fontSize = 14.sp)
            Text(
                if (tree.available) "Kalıcı erişim açık" else "Erişim kayboldu — kaldırıp yeniden ekle",
                color = if (tree.available) SkyGreen else SkyAmber,
                fontSize = 11.sp
            )
        }
        OutlinedButton(onClick = onRemove) { Text("Kaldır") }
    }
}
