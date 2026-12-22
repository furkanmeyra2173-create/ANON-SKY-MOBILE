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

class RootCapabilityProbe {

    /**
     * Checks whether a root manager grants this app a basic identity query.
     * It never executes model-generated shell commands or changes system state.
     * The check runs only after the user taps the diagnostic action.
     */
    suspend fun check(): RootState = withContext(Dispatchers.IO) {
        try {
            val process = ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()

            val completed = process.waitFor(8, TimeUnit.SECONDS)
            if (!completed) {
                process.destroyForcibly()
                return@withContext RootState.TIMED_OUT
            }

            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (process.exitValue() == 0 && output.contains("uid=0")) {
                RootState.AVAILABLE
            } else {
                RootState.NOT_AVAILABLE
            }
        } catch (_: Exception) {
            RootState.ERROR
        }
    }
}
