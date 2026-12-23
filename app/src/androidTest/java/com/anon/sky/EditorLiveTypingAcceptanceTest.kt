package com.anon.sky

import android.provider.Settings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anon.sky.device.AccessibilityRuntime
import com.anon.sky.device.SkyAccessibilityService
import com.anon.sky.device.TaskEngine
import com.anon.sky.device.UiActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the production live-typing path (UiActions.typeArtifact, the same method TYPE_ARTIFACT
 * calls) against the code editor that is open in the foreground on the device.
 *
 * Instrumentation starts in the target process, which ends the previously bound accessibility
 * service. The host script re-enables the service with `adb shell settings put secure
 * enabled_accessibility_services ...` while this test waits, then the test drives the real
 * SkyAccessibilityService instance that Android binds into the instrumented process.
 */
@RunWith(AndroidJUnit4::class)
class EditorLiveTypingAcceptanceTest {
    private fun activeService(): SkyAccessibilityService? {
        val field = AccessibilityRuntime::class.java.getDeclaredField("activeService")
        field.isAccessible = true
        return field.get(AccessibilityRuntime) as? SkyAccessibilityService
    }

    private fun uiOf(service: SkyAccessibilityService): UiActions {
        val engineField = SkyAccessibilityService::class.java.getDeclaredField("taskEngine")
        engineField.isAccessible = true
        val engine = engineField.get(service) as TaskEngine
        val uiField = TaskEngine::class.java.getDeclaredField("ui")
        uiField.isAccessible = true
        return uiField.get(engine) as UiActions
    }

    private fun waitForAccessibilityService(): SkyAccessibilityService? {
        Log.i("AnonSkyTest", "Waiting for the host to re-enable the accessibility service...")
        val deadline = System.currentTimeMillis() + 25_000
        var service = activeService()
        while (service == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(200)
            service = activeService()
        }
        // Give the service a moment to finish connecting and registering its window token.
        Thread.sleep(700)
        return service
    }

    @Test
    fun typeArtifact_typesLiveIntoFocusedEditor() = runBlocking {
        val service = waitForAccessibilityService()
        assumeTrue("Erişilebilirlik servisi test sırasında bağlanamadı", service != null)
        val ui = uiOf(service!!)
        val before = AccessibilityRuntime.inspectActiveWindow()
        val code = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8">
              <title>ANON SKY Test</title>
              <style>
                body { font-family: sans-serif; background: #0b1a2b; color: #e6f4ff; text-align: center; }
                h1 { color: #38b8ff; }
              </style>
            </head>
            <body>
              <h1>Merhaba ANON SKY</h1>
              <p id="durum">Canlı yazıldı</p>
              <script>
                document.getElementById("durum").textContent = "JavaScript çalışıyor: " + (2 + 3);
              </script>
            </body>
            </html>
        """.trimIndent()

        val steps = mutableListOf<Pair<Int, Int>>()
        val started: Long
        val result: com.anon.sky.core.ActionResult
        // Run on the main thread like the production TaskEngine does (WindowManager needs a Looper).
        withContext(Dispatchers.Main) {
            // Same protocol the agent follows: clear any placeholder/content before typing the artifact.
            val cleared = ui.clearText()
            Log.i("AnonSkyTest", "CLEAR_TEXT ok=${cleared.ok} msg=${cleared.message}")
            Thread.sleep(300)
            started = System.currentTimeMillis()
            result = ui.typeArtifact("index.html", code) { typed, total -> steps.add(typed to total) }
        }
        val elapsed = System.currentTimeMillis() - started
        Log.i("AnonSkyTest", "TYPE_ARTIFACT ok=${result.ok} msg=${result.message}")
        Log.i("AnonSkyTest", "TYPE_ARTIFACT progressSteps=${steps.size} first=${steps.firstOrNull()} last=${steps.lastOrNull()} elapsed=${elapsed}ms")
        Log.i("AnonSkyTest", "BEFORE: ${before.replace('\n', ' ').take(300)}")
        assertTrue("Canlı yazma başarısız: ${result.message}", result.ok)
        assertTrue("Kademeli ilerleme adımları bekleniyordu: ${steps.size}", steps.size >= 5)
        assertTrue("Son adım tüm karakterlere ulaşmalı: ${steps.lastOrNull()}", steps.lastOrNull() == (code.length to code.length))
        assertTrue("Yazma ekranda adım adım sürmeli: ${elapsed}ms", elapsed >= 300)
    }
}
