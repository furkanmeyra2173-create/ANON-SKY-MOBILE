package com.anon.sky

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anon.sky.core.ActionResult
import com.anon.sky.device.AccessibilityRuntime
import com.anon.sky.device.SkyAccessibilityService
import com.anon.sky.device.TaskEngine
import com.anon.sky.device.UiActions
import com.anon.sky.files.LocalPreviewServer
import com.anon.sky.files.WorkspaceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end acceptance for the live chain on the latest build:
 *   live typing into the editor opened on a SAF folder in shared storage
 *   -> save through the editor's own "Save file" button
 *   -> the bytes land in shared storage (Documents/acode_proje/index.html)
 *   -> OPEN_PREVIEW (LocalPreviewServer + UiActions.openUrl) shows the saved file in the browser.
 *
 * Device preconditions (set up before instrumentation starts):
 *  - Acode has Documents/acode_proje added via SAF and opened as a folder,
 *    its fresh (empty) index.html is open in the editor and the editor is focused.
 *  - The host re-enables the accessibility service while this test waits
 *    (the same workaround as EditorLiveTypingAcceptanceTest).
 */
@RunWith(AndroidJUnit4::class)
class LiveSavePreviewChainAcceptanceTest {
    private val sharedPath = "Documents/acode_proje/index.html"
    private val sharedFile: File
        get() = File("/storage/emulated/0/$sharedPath")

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
        Thread.sleep(700)
        return service
    }

    private fun snap(tag: String): String {
        val text = AccessibilityRuntime.inspectActiveWindow().replace("\n", " | ")
        Log.i("AnonSkyTest", "$tag: " + text.take(900))
        return text
    }

    @Test
    fun liveType_saveToSharedFolder_openInBrowser(): Unit = runBlocking {
        val service = waitForAccessibilityService()
        assumeTrue("Erişilebilirlik servisi test sırasında bağlanamadı", service != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = WorkspaceStore(context)
        val ui = uiOf(service!!)

        // 1) Start state: empty shared file created by Acode, editor is the active window.
        val startSnap = snap("CHAIN_START_WINDOW")
        val startBytes = sharedFile.length()
        Log.i("AnonSkyTest", "CHAIN_START sharedPath=$sharedPath exists=${sharedFile.exists()} bytes=$startBytes hasSharedAccess=${store.hasSharedAccess()}")
        assertTrue(
            "Acode düzenleyicisi ön planda olmalı (index.html): " + startSnap.take(200),
            startSnap.contains("index.html")
        )
        assertTrue(
            "Açık dosya paylaşılan klasörde olmalı (Documents/acode_proje): " + startSnap.take(240),
            startSnap.contains("Documents/acode_proje")
        )
        assertTrue(
            "Ön koşul: Acode paylaşılan klasörde boş index.html oluşturmuş olmalı (bayt=$startBytes)",
            sharedFile.exists() && startBytes == 0L
        )

        // 2) Live typing into the focused editor (production TYPE_ARTIFACT path).
        val code = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8">
              <title>ANON SKY Zincir Testi</title>
              <style>
                body { font-family: sans-serif; background: #0b1a2b; color: #e6f4ff; text-align: center; }
                h1 { color: #38b8ff; }
              </style>
            </head>
            <body>
              <h1>Merhaba ANON SKY</h1>
              <p id="durum">Canlı yazıldı</p>
              <p id="zincir">Acode paylaşılan klasöre kaydetti</p>
              <script>
                document.getElementById("durum").textContent = "JavaScript çalışıyor: " + (2 + 3);
              </script>
            </body>
            </html>
        """.trimIndent()
        val steps = mutableListOf<Pair<Int, Int>>()
        val started: Long
        val typed: ActionResult
        withContext(Dispatchers.Main) {
            val cleared = ui.clearText()
            Log.i("AnonSkyTest", "CHAIN_CLEAR ok=${cleared.ok} msg=${cleared.message}")
            Thread.sleep(300)
            started = System.currentTimeMillis()
            typed = ui.typeArtifact("index.html", code) { done, total -> steps.add(done to total) }
        }
        val elapsed = System.currentTimeMillis() - started
        Log.i(
            "AnonSkyTest",
            "CHAIN_TYPE ok=${typed.ok} steps=${steps.size} first=${steps.firstOrNull()} last=${steps.lastOrNull()} " +
                "elapsed=${elapsed}ms chars=${code.length} msg=${typed.message}"
        )
        assertTrue("Canlı yazma başarısız: ${typed.message}", typed.ok)
        assertTrue("Kademeli ilerleme adımları bekleniyordu: ${steps.size}", steps.size >= 5)
        assertTrue("Son adım tüm karakterlere ulaşmalı: ${steps.lastOrNull()}", steps.lastOrNull() == (code.length to code.length))
        assertTrue("Yazma ekranda adım adım sürmeli: ${elapsed}ms", elapsed >= 300)
        snap("CHAIN_AFTER_TYPING")
        Log.i("AnonSkyTest", "CHAIN_BEFORE_SAVE bytesOnDisk=${sharedFile.length()}")

        // 3) Save through Acode's own UI button. Nothing is written by the test itself.
        val saved = withContext(Dispatchers.Main) { ui.tap("Save file") }
        Log.i("AnonSkyTest", "CHAIN_TAP_SAVE ok=${saved.ok} msg=${saved.message}")
        assertTrue("Acode'un kaydet düğmesine dokunulamadı: ${saved.message}", saved.ok)

        // 4) Wait until the shared file on disk holds exactly the typed HTML.
        var diskText = ""
        val deadline = System.currentTimeMillis() + 12_000
        while (System.currentTimeMillis() < deadline) {
            delay(300)
            diskText = runCatching { sharedFile.readText() }.getOrDefault("")
            if (diskText.isNotEmpty() && diskText.trim() == code.trim()) break
        }
        val savedOnDisk = sharedFile.exists() && diskText.trim() == code.trim()
        Log.i(
            "AnonSkyTest",
            "CHAIN_SAVED_FILE exists=${sharedFile.exists()} bytes=${sharedFile.length()} mtime=${sharedFile.lastModified()} matches=$savedOnDisk"
        )
        if (!savedOnDisk) {
            Log.i("AnonSkyTest", "CHAIN_SAVED_FILE_CONTENT: " + diskText.take(300).replace("\n", " | "))
            snap("CHAIN_AFTER_SAVE_WINDOW")
        }
        assertTrue("Acode dosyayı paylaşılan klasöre kaydetmedi (bayt=${sharedFile.length()})", savedOnDisk)
        val viaStore = withContext(Dispatchers.IO) { store.readText(sharedPath).getOrThrow() }
        assertEquals("WorkspaceStore paylaşılan dosyayı aynı içerikle okumalı", code.trim(), viaStore.trim())
        snap("CHAIN_AFTER_SAVE_WINDOW")

        // 5) OPEN_PREVIEW: serve the saved shared file on localhost and open it in the browser.
        val url = withContext(Dispatchers.IO) { LocalPreviewServer.createPreview(context, sharedPath).getOrThrow() }
        val opened = withContext(Dispatchers.Main) { ui.openUrl(url) }
        Log.i("AnonSkyTest", "CHAIN_OPEN_PREVIEW url=$url ok=${opened.ok} msg=${opened.message}")
        assertTrue("Tarayıcıda önizleme açılamadı: ${opened.message}", opened.ok)
        delay(4_000)
        snap("CHAIN_BROWSER_WINDOW")
        // Let Chrome load and render the page before instrumentation tears the process down.
        Thread.sleep(8_000)
        snap("CHAIN_BROWSER_RENDERED")
    }
}
