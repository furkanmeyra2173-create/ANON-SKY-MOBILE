package com.anon.sky

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anon.sky.device.AccessibilityRuntime
import com.anon.sky.device.SkyAccessibilityService
import com.anon.sky.device.TaskEngine
import com.anon.sky.device.UiActions
import com.anon.sky.files.LocalPreviewServer
import com.anon.sky.files.WorkspaceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the production OPEN_PREVIEW path against the browser that is in the foreground:
 * a saved HTML file in shared storage -> LocalPreviewServer -> UiActions.openUrl(http://127.0.0.1:...).
 * The host script re-enables the accessibility service while this test waits (see
 * EditorLiveTypingAcceptanceTest for the same instrumentation workaround).
 */
@RunWith(AndroidJUnit4::class)
class PreviewInBrowserAcceptanceTest {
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

    @Test
    fun openPreview_opensSavedHtmlInBrowser() = runBlocking {
        val service = waitForAccessibilityService()
        assumeTrue("Erişilebilirlik servisi test sırasında bağlanamadı", service != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = WorkspaceStore(context)
        val path = "Documents/acode_proje/index.html"
        // Exact bytes Acode saved to its Terminal Public folder after the live typing test.
        val acodeSavedHtml = """<!doctype html>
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
</html>"""
        if (!store.exists(path)) {
            val seed = runCatching { store.writeText(path, acodeSavedHtml).getOrThrow() }
            val top = runCatching { store.list("Documents").getOrThrow().map { it.name } }
                .getOrElse { listOf("HATA:" + it.message) }
            val inner = runCatching { store.list("Documents/acode_proje").getOrThrow().map { it.name } }
                .getOrElse { listOf("HATA:" + it.message) }
            Log.i("AnonSkyTest", "SEED sonuc=$seed top=$top icerik=$inner")
            seed.getOrThrow()
            Log.i("AnonSkyTest", "SEEDED: Acode'un kaydettiği HTML, ANON SKY WorkspaceStore ile paylaşılan Documents klasörüne yazıldı")
        }
        Log.i("AnonSkyTest", "hasSharedAccess=${store.hasSharedAccess()} connected=${store.isConnected()} exists=${store.exists(path)}")
        val html = store.readText(path).getOrThrow()
        assertTrue("Kayıtlı HTML beklenen içeriği taşımıyor", html.contains("Merhaba ANON SKY"))
        val url = withContext(Dispatchers.IO) { LocalPreviewServer.createPreview(context, path).getOrThrow() }
        val ui = uiOf(service!!)
        val opened = withContext(Dispatchers.Main) { ui.openUrl(url) }
        Log.i("AnonSkyTest", "OPEN_PREVIEW url=$url ok=${opened.ok} msg=${opened.message}")
        assertTrue("Tarayıcı önizlemesi açılamadı: ${opened.message}", opened.ok)
        // Let Chrome load and render the page before instrumentation tears the process down.
        Thread.sleep(9_000)
    }
}
