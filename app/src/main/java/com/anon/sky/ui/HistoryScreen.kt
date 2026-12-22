package com.anon.sky.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anon.sky.core.TaskHistoryStore

/** "Görev Geçmişi" panel: bounded on-device log of task steps and results. */
@Composable
fun HistoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember { TaskHistoryStore(context) }
    var entries by remember { mutableStateOf(store.readAll()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            ScreenHeader("Görev Geçmişi", "Son görevler ve adımlar · cihazda saklanır", onBack)
        }
        if (entries.isNotEmpty()) {
            OutlinedButton(onClick = {
                store.clear()
                entries = emptyList()
            }) {
                Text("Geçmişi Temizle")
            }
        }
        if (entries.isEmpty()) {
            SkyCard {
                Text("Henüz görev kaydı yok.", color = SkyMuted, fontSize = 13.sp)
                Text("Ana ekrandan bir görev başlattığında her adım burada listelenir.", color = SkyMuted, fontSize = 12.sp)
            }
        } else {
            entries.asReversed().forEach { entry ->
                SkyCard {
                    Text(entry, color = SkyText, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }
    }
}
