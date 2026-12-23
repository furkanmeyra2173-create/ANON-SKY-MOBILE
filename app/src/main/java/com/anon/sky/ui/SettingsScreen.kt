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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anon.sky.core.label
import com.anon.sky.device.AccessibilityRuntime
import kotlin.math.roundToInt

/** "Ayarlar" panel: overlay opacity, conversation controls and app info. */
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("anon_sky_orbit", Context.MODE_PRIVATE)
    }
    remember { AccessibilityRuntime.ensureConversation(context); true }
    val micState by AccessibilityRuntime.microphoneState.collectAsState()
    var opacity by remember { mutableFloatStateOf(prefs.getInt("opacity", 88).coerceIn(30, 100).toFloat()) }
    var conversationMessage by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        ScreenHeader("Ayarlar", "ORBIT görünümü, sohbet ve uygulama bilgisi", onBack)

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
            Overline("SOHBET VE MİKROFON")
            Text(
                "AI yanıtları yalnızca yazılı gösterilir; uygulama yanıtları sesli okumaz. Mikrofon oturumu görevden bağımsızdır: " +
                    "görev bitince, hata verince veya Durdur'a basınca kapanmaz. Yalnızca sen kapatınca ya da Android izni kaldırınca kapanır.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            Text("Mikrofon oturumu: ${micState.label()}", color = SkyText, fontSize = 13.sp)
            Button(onClick = {
                AccessibilityRuntime.clearConversation()
                conversationMessage = "Sohbet geçmişi cihazdan silindi."
            }) {
                Text("Sohbeti Temizle")
            }
            if (conversationMessage.isNotBlank()) {
                Text(conversationMessage, color = SkyMuted, fontSize = 12.sp)
            }
        }

        SkyCard {
            Overline("UYGULAMA")
            Text("ANON SKY Mobile · v1.3.0", color = SkyText, fontSize = 14.sp)
            Text(
                "Full AI Computer Use ve Android kontrol sistemi. API anahtarları Android Keystore ile şifrelenir; " +
                    "sohbet ve görev geçmişi cihazda kalır. Arayüz yalnızca siyah, beyaz ve gri kullanır.",
                color = SkyMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        }
    }
}
