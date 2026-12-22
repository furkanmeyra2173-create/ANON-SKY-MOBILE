package com.anon.sky

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.anon.sky.ui.AiSettingsScreen
import com.anon.sky.ui.ConnectionsScreen
import com.anon.sky.ui.HistoryScreen
import com.anon.sky.ui.HomeScreen
import com.anon.sky.ui.PermissionsScreen
import com.anon.sky.ui.SettingsScreen
import com.anon.sky.ui.SkyBg
import com.anon.sky.ui.SkyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SkyTheme {
                SkyApp()
            }
        }
    }
}

/**
 * Single-activity shell: the home screen (ORBIT CORE) plus the five panels
 * listed in its bottom menu. No coding tab and no workspace tab.
 */
@Composable
private fun SkyApp() {
    var route by rememberSaveable { mutableStateOf("home") }
    BackHandler(enabled = route != "home") { route = "home" }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SkyBg)
            .systemBarsPadding()
    ) {
        when (route) {
            "settings" -> SettingsScreen(onBack = { route = "home" })
            "ai" -> AiSettingsScreen(onBack = { route = "home" })
            "connections" -> ConnectionsScreen(onBack = { route = "home" })
            "history" -> HistoryScreen(onBack = { route = "home" })
            "permissions" -> PermissionsScreen(onBack = { route = "home" })
            else -> HomeScreen(onOpen = { route = it })
        }
    }
}
