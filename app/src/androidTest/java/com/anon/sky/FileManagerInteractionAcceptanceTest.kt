package com.anon.sky

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anon.sky.device.AccessibilityRuntime
import com.anon.sky.device.SkyAccessibilityService
import com.anon.sky.device.TaskEngine
import com.anon.sky.device.UiActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the production UiActions against two different file managers:
 *  - the system file manager (DocumentsUI, package com.google.android.documentsui)
 *  - Material Files (me.zhanghai.android.files)
 * The host script re-enables the accessibility service while this test waits.
 */
@RunWith(AndroidJUnit4::class)
class FileManagerInteractionAcceptanceTest {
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
    fun interactsWithSystemFilesAndMaterialFiles() = runBlocking {
        val service = waitForAccessibilityService()
        assumeTrue("Erişilebilirlik servisi test sırasında bağlanamadı", service != null)
        val ui = uiOf(service!!)
        val apps = ui.installedApps()
        Log.i(
            "AnonSkyTest",
            "FILE_MANAGER_APPS " + apps.filter { (label, pkg) ->
                pkg.contains("documentsui") || pkg.contains("zhanghai") || pkg.contains("amaze") ||
                    label.contains("Files", ignoreCase = true)
            }
        )

        // 1) System file manager (DocumentsUI)
        val openSystem = ui.openApp("com.google.android.documentsui")
        Log.i("AnonSkyTest", "OPEN_SYSTEM_FILES ok=${openSystem.ok} msg=${openSystem.message}")
        assertTrue("Sistem dosya yöneticisi açılamadı: ${openSystem.message}", openSystem.ok)
        delay(3000)
        snap("SNAP_SYSTEM_FILES_HOME")
        val tapRoots = withContext(Dispatchers.Main) { ui.tap("Show roots") }
        Log.i("AnonSkyTest", "SYSTEM_TAP_ShowRoots ok=${tapRoots.ok} msg=${tapRoots.message}")
        delay(1500)
        snap("SNAP_SYSTEM_FILES_ROOTS")
        val tapInternal = withContext(Dispatchers.Main) { ui.tap("Internal storage") }
        Log.i("AnonSkyTest", "SYSTEM_TAP_InternalStorage ok=${tapInternal.ok} msg=${tapInternal.message}")
        delay(1800)
        snap("SNAP_SYSTEM_FILES_INTERNAL")
        val tapDocs = withContext(Dispatchers.Main) { ui.tap("Documents") }
        Log.i("AnonSkyTest", "SYSTEM_TAP_Documents ok=${tapDocs.ok} msg=${tapDocs.message}")
        delay(2000)
        val systemDocsSnap = snap("SNAP_SYSTEM_FILES_DOCUMENTS")
        Log.i("AnonSkyTest", "SYSTEM_FILES_SEES_FILES " + (systemDocsSnap.contains("acode_proje") || systemDocsSnap.contains("index.html")))

        // 2) Material Files (third-party file manager)
        val openMaterial = ui.openApp("me.zhanghai.android.files")
        Log.i("AnonSkyTest", "OPEN_MATERIAL_FILES ok=${openMaterial.ok} msg=${openMaterial.message}")
        assertTrue("Material Files açılamadı: ${openMaterial.message}", openMaterial.ok)
        delay(4000)
        snap("SNAP_MATERIAL_HOME")
        val tapMfDocs = withContext(Dispatchers.Main) { ui.tap("Documents") }
        Log.i("AnonSkyTest", "MATERIAL_TAP_Documents ok=${tapMfDocs.ok} msg=${tapMfDocs.message}")
        assertTrue("Material Files içinde Documents klasörüne dokunulamadı: ${tapMfDocs.message}", tapMfDocs.ok)
        delay(2500)
        val materialDocsSnap = snap("SNAP_MATERIAL_DOCUMENTS")
        assertTrue(
            "Material Files Documents klasöründe acode_proje/index.html görünmedi: " + materialDocsSnap.take(260),
            materialDocsSnap.contains("acode_proje", ignoreCase = true) || materialDocsSnap.contains("index.html", ignoreCase = true)
        )
        // Give the host a moment to capture the screen after the final assertion.
        Thread.sleep(1500)
    }
}
