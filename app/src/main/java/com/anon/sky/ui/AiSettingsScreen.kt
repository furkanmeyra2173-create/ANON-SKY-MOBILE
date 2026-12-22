package com.anon.sky.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anon.sky.ai.AIProvider
import com.anon.sky.ai.MultiProviderBrain
import com.anon.sky.ai.SecureKeyStore
import kotlinx.coroutines.launch

/** "AI Ayarları" panel: provider selection, encrypted BYOK keys, model override and connection test. */
@Composable
fun AiSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val keyStore = remember { SecureKeyStore(context) }
    val brain = remember { MultiProviderBrain(context, keyStore) }
    val scope = rememberCoroutineScope()

    var provider by remember { mutableStateOf(brain.selectedProvider()) }
    var keyInput by remember { mutableStateOf("") }
    var modelInput by remember { mutableStateOf(brain.modelFor(provider)) }
    var hasKey by remember { mutableStateOf(brain.hasKey(provider)) }
    var message by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ScreenHeader("AI Ayarları", "Sağlayıcı, API anahtarı ve model", onBack)

        SkyCard {
            Overline("SAĞLAYICI")
            AIProvider.entries.forEach { entry ->
                val selected = entry == provider
                Surface(
                    onClick = {
                        provider = entry
                        brain.selectProvider(entry)
                        keyInput = ""
                        modelInput = brain.modelFor(entry)
                        hasKey = brain.hasKey(entry)
                        message = "${entry.title} seçildi."
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = if (selected) Color(0xFF123253) else SkySurfaceLow,
                    border = BorderStroke(1.dp, if (selected) SkyCyan else SkyBorder.copy(alpha = 0.6f))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.title, color = SkyText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "Varsayılan: ${entry.defaultModel}" +
                                    if (entry.supportsVision) " · görsel destekli" else " · görsel yok (OCR metni kullanılır)",
                                color = SkyMuted,
                                fontSize = 11.sp
                            )
                        }
                        if (selected) Text("SEÇİLİ", color = SkyCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        SkyCard {
            Overline("API ANAHTARI · ${provider.title.uppercase()}")
            Text(
                if (hasKey) "Anahtar kayıtlı (Android Keystore ile şifreli)." else "Bu sağlayıcı için kayıtlı anahtar yok.",
                color = if (hasKey) SkyGreen else SkyMuted,
                fontSize = 12.sp
            )
            OutlinedTextField(
                value = keyInput,
                onValueChange = { keyInput = it.trim().take(300) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(provider.keyHint, color = SkyMuted) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = keyInput.isNotBlank(),
                    onClick = {
                        runCatching { keyStore.save(provider.name, keyInput) }
                            .onSuccess {
                                hasKey = true
                                keyInput = ""
                                message = "${provider.title} API anahtarı kaydedildi."
                            }
                            .onFailure { message = "Kaydedilemedi: ${it.message?.take(80)}" }
                    }
                ) { Text("Kaydet") }
                OutlinedButton(
                    enabled = hasKey,
                    onClick = {
                        keyStore.delete(provider.name)
                        hasKey = false
                        message = "${provider.title} anahtarı silindi."
                    }
                ) { Text("Sil") }
            }
            Text(
                "Anahtarlar cihazda şifreli saklanır; kaynak koda veya depoya yazılmaz.",
                color = SkyMuted,
                fontSize = 11.sp
            )
        }

        SkyCard {
            Overline("MODEL")
            OutlinedTextField(
                value = modelInput,
                onValueChange = { modelInput = it.trim().take(80) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(provider.defaultModel, color = SkyMuted) },
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    brain.saveModel(provider, modelInput)
                    modelInput = brain.modelFor(provider)
                    message = "Model güncellendi: ${brain.modelFor(provider)}"
                }) { Text("Modeli Kaydet") }
                Button(
                    enabled = hasKey && !testing,
                    onClick = {
                        testing = true
                        message = "Bağlantı test ediliyor…"
                        scope.launch {
                            message = brain.testConnection(provider)
                            testing = false
                        }
                    }
                ) { Text(if (testing) "Test ediliyor…" else "Bağlantıyı Test Et") }
            }
        }

        if (message.isNotBlank()) {
            InfoBox("DURUM", message)
        }
    }
}
