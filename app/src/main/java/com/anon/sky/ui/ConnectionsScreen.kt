package com.anon.sky.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anon.sky.ai.GitHubClient
import com.anon.sky.ai.SecureKeyStore
import com.anon.sky.files.WorkspaceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Bağlantılar" panel: GitHub token and the user-granted workspace folder. */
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
    var folderLabel by remember { mutableStateOf(workspace.folderLabel()) }
    var workspaceStatus by remember { mutableStateOf("") }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            scope.launch {
                workspaceStatus = "Klasör bağlanıyor…"
                val result = withContext(Dispatchers.IO) { workspace.connect(uri) }
                result.onSuccess {
                    folderLabel = workspace.folderLabel()
                    workspaceStatus = it
                }.onFailure {
                    workspaceStatus = "Bağlanamadı: ${it.message?.take(140)}"
                }
            }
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
        ScreenHeader("Bağlantılar", "GitHub hesabı ve çalışma klasörü", onBack)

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
            Overline("ÇALIŞMA KLASÖRÜ")
            Text("Seçili klasör: $folderLabel", color = SkyText, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { folderPicker.launch(null) }) { Text("Klasör Seç") }
                OutlinedButton(
                    enabled = folderLabel != "Seçilmedi",
                    onClick = {
                        workspace.disconnect()
                        folderLabel = workspace.folderLabel()
                        workspaceStatus = "Çalışma klasörü bağlantısı kaldırıldı."
                    }
                ) { Text("Kaldır") }
            }
            if (workspaceStatus.isNotBlank()) {
                Text(workspaceStatus, color = SkyCyan, fontSize = 12.sp)
            }
            Text(
                "Ajan dosyaları yalnızca bu klasörde okur ve yazar. Bir dosyanın üzerine yazılmadan önce önceki sürüm yedeklenir; ajan RESTORE_FILE ile geri alabilir.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        SkyCard {
            Overline("DESTEKLENEN ORTAMLAR")
            Text(
                "• Kullanıcının seçtiği klasörler (Android SAF)\n" +
                    "• ZArchiver, dosya yöneticileri, kod editörleri, ayarlar ve tarayıcılar (erişilebilirlik ile)\n" +
                    "• GitHub depoları (token ile)\n" +
                    "• Root varsa: cihaz kabuğu, paket ve sistem komutları (yoksa erişilebilirlik kullanılır)\n" +
                    "• Bulut proje ortamları: yalnızca tarayıcı üzerinden, erişilebilirlik ile",
                color = SkyText,
                fontSize = 12.sp,
                lineHeight = 19.sp
            )
        }
    }
}
