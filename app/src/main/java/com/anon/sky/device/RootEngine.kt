package com.anon.sky.device

import java.util.concurrent.TimeUnit

/**
 * Real root bridge. Nothing here pretends to have root: [isAvailable] runs
 * `su -c id` and checks for uid=0. When no root exists the caller must use
 * accessibility and SAF instead.
 */
object RootEngine {
    data class ShellResult(val ok: Boolean, val output: String, val exitCode: Int)

    @Volatile private var cached: Boolean? = null

    fun isAvailable(refresh: Boolean = false): Boolean {
        if (!refresh) cached?.let { return it }
        val result = runRaw("id", 2_500L)
        val root = result.exitCode == 0 && result.output.contains("uid=0")
        cached = root
        return root
    }

    /** Runs a shell command through `su -c`. Blocking; call from an IO dispatcher. */
    fun run(command: String, timeoutMs: Long = 25_000L): ShellResult {
        if (command.isBlank()) return ShellResult(false, "Komut boş.", -1)
        return runRaw(command, timeoutMs)
    }

    private fun runRaw(command: String, timeoutMs: Long): ShellResult {
        return try {
            val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val output = StringBuilder()
            val reader = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { input ->
                        val buffer = CharArray(2048)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            synchronized(output) {
                                if (output.length < MAX_OUTPUT) output.append(buffer, 0, count)
                            }
                        }
                    }
                }
            }.apply { isDaemon = true; start() }
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                runCatching { process.destroyForcibly() }
                reader.join(600L)
                val partial = synchronized(output) { output.toString().trim() }
                return ShellResult(false, (partial + "\nKomut zaman aşımına uğradı.").trim(), -1)
            }
            reader.join(1_200L)
            val text = synchronized(output) { output.toString().trim() }
            val code = process.exitValue()
            ShellResult(code == 0, text, code)
        } catch (error: Exception) {
            ShellResult(false, "su çalıştırılamadı: ${error.message ?: "bilinmeyen hata"}", -1)
        }
    }

    private const val MAX_OUTPUT = 60_000
}
