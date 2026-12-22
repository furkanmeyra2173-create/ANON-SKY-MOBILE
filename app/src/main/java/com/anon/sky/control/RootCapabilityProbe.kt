package com.anon.sky.control

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

enum class RootState {
    AVAILABLE,
    NOT_AVAILABLE,
    TIMED_OUT,
    ERROR
}

data class RootDiagnostics(
    val state: RootState,
    val summary: String
)

class RootCapabilityProbe {

    /**
     * Runs only after an explicit user tap. The command script is fixed and
     * read-only: it cannot accept model/user supplied shell input.
     */
    suspend fun inspect(): RootDiagnostics = withContext(Dispatchers.IO) {
        val script = """
            id
            printf '\n__SKY_SELINUX__\n'
            getenforce 2>/dev/null
            printf '\n__SKY_ANDROID__\n'
            getprop ro.build.version.release
            printf '\n__SKY_DEVICE__\n'
            getprop ro.product.model
            printf '\n__SKY_SU_VERSION__\n'
            su -v 2>/dev/null
            printf '\n__SKY_SU_BUILD__\n'
            su -V 2>/dev/null
        """.trimIndent()

        var process: Process? = null
        try {
            process = ProcessBuilder("su", "-c", script)
                .redirectErrorStream(true)
                .start()

            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@withContext RootDiagnostics(
                    RootState.TIMED_OUT,
                    "Root yöneticisi 8 saniye içinde yanıt vermedi. Cihazı yeniden başlatıp tekrar deneyebilirsin."
                )
            }

            val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
            val exitCode = process.exitValue()
            if (exitCode != 0 || !output.contains("uid=0")) {
                return@withContext RootDiagnostics(
                    RootState.NOT_AVAILABLE,
                    "Root erişimi verilmedi veya cihazda kullanılabilir bir su servisi bulunamadı. Root yöneticisindeki izin isteğini kontrol et."
                )
            }

            fun section(marker: String, nextMarker: String? = null): String {
                val start = output.indexOf(marker)
                if (start < 0) return ""
                val valueStart = start + marker.length
                val end = nextMarker?.let { output.indexOf(it, valueStart) } ?: output.length
                if (end < 0) return output.substring(valueStart).trim()
                return output.substring(valueStart, end).trim()
            }

            val selinux = section("__SKY_SELINUX__", "__SKY_ANDROID__").ifBlank { "Bilinmiyor" }
            val android = section("__SKY_ANDROID__", "__SKY_DEVICE__").ifBlank { "Bilinmiyor" }
            val device = section("__SKY_DEVICE__", "__SKY_SU_VERSION__").ifBlank { "Bilinmiyor" }
            val suVersion = section("__SKY_SU_VERSION__", "__SKY_SU_BUILD__")
            val suBuild = section("__SKY_SU_BUILD__")

            val fingerprint = (suVersion + " " + suBuild).lowercase()
            val manager = when {
                "magisk" in fingerprint -> "Magisk (sürüm çıktısından algılandı)"
                "kernelsu" in fingerprint || "kernel su" in fingerprint -> "KernelSU (sürüm çıktısından algılandı)"
                "apatch" in fingerprint -> "APatch (sürüm çıktısından algılandı)"
                else -> "Bilinmiyor / sürüm bilgisi sunulmadı"
            }

            RootDiagnostics(
                RootState.AVAILABLE,
                buildString {
                    appendLine("Root erişimi: UID 0 doğrulandı")
                    appendLine("Root yöneticisi: $manager")
                    appendLine("Android sürümü: $android")
                    appendLine("Cihaz modeli: $device")
                    appendLine("SELinux: $selinux")
                    if (suVersion.isNotBlank()) appendLine("su sürümü: $suVersion")
                    if (suBuild.isNotBlank()) appendLine("su derlemesi: $suBuild")
                    append("Bu kontrol yalnızca salt okunur tanılama yaptı; sistem ayarları değiştirilmedi.")
                }.trim()
            )
        } catch (_: Exception) {
            RootDiagnostics(
                RootState.ERROR,
                "Root tanılaması başlatılamadı. su servisi veya root yöneticisi kullanılamıyor olabilir."
            )
        } finally {
            process?.destroy()
        }
    }

    /** Compatibility helper for callers that only need the root state. */
    suspend fun check(): RootState = inspect().state
}
