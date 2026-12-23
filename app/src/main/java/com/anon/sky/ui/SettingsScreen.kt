package com.anon.sky.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anon.sky.device.AccessibilityRuntime
import kotlin.math.roundToInt

/** "Ayarlar" panel: overlay opacity, voice test and app info. */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("anon_sky_orbit", Context.MODE_PRIVATE)
    }
    var opacity by remember { mutableFloatStateOf(prefs.getInt("opacity", 88).coerceIn(30, 100).toFloat()) }
    var voiceMessage by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ScreenHeader("Ayarlar", "ORBIT görünümü, ses ve uygulama bilgisi", onBack)

        SkyCard {
            Overline("ORBIT YÜZEN DÜĞME SAYDAMLIĞI")
            Text("%${opacity.roundToInt()}", color = SkyText, fontSize = 20.sp)
            Slider(
                value = opacity,
                onValueChange = { value ->
                    opacity = value
                    val percent = value.roundToInt().coerceIn(30, 100)
                    prefs.edit().putInt("opacity", percent).apply()
                    AccessibilityRuntime.setOverlayOpacity(percent)
                },
                valueRange = 30f..100f
            )
            Text(
                "Ayar yüzen düğmeye hemen uygulanır ve kaydedilir. Düğme açıkken değeri değiştirdiğinde saydamlık anında güncellenir.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }

        SkyCard {
            Overline("SES")
            Text(
                "Sesli yanıt cihazın TTS servisini kullanır. Komutlar konuşulan dilde algılanır ve aynı dilde yanıtlanır.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            Button(onClick = {
                voiceMessage = if (AccessibilityRuntime.testSpeak()) {
                    "Test sesi gönderildi."
                } else {
                    "Erişilebilirlik servisi kapalı olduğu için ses çalınamadı."
                }
            }) {
                Text("Sesli Yanıtı Test Et")
            }
            if (voiceMessage.isNotBlank()) {
                Text(voiceMessage, color = SkyCyan, fontSize = 12.sp)
            }
        }

        SkyCard {
            Overline("UYGULAMA")
            Text("ANON SKY Mobile · v1.2.0", color = SkyText, fontSize = 14.sp)
            Text(
                "Full AI Computer Use ve Android kontrol sistemi. API anahtarları Android Keystore ile şifrelenir; görev geçmişi cihazda kalır.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }
    }
}
