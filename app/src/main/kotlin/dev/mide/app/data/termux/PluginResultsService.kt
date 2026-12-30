package dev.mide.app.data.termux

import android.app.Service
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap

/**
 * Receives the PendingIntent result from Termux's RUN_COMMAND service.
 * Result bundle keys mirror TermuxConstants.TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE_*.
 */
class PluginResultsService : Service() {

    companion object {
        const val EXTRA_EXECUTION_ID = "dev.mide.app.EXTRA_EXECUTION_ID"
        const val ACTION_RESULT = "dev.mide.app.TERMUX_RESULT"

        val pendingResults = ConcurrentHashMap<Int, CompletableDeferred<CommandResult>>()
        private var nextId = 1000

        @Synchronized
        fun nextExecutionId(): Int = nextId++
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bundle = intent?.getBundleExtra("result")
        val executionId = intent?.getIntExtra(EXTRA_EXECUTION_ID, -1) ?: -1
        val deferred = pendingResults.remove(executionId)
        if (deferred != null) {
            if (bundle == null) {
                deferred.complete(CommandResult(exitCode = -1, error = "Termux returned no result bundle"))
            } else {
                val stdout = bundle.getString("stdout").orEmpty()
                val stderr = bundle.getString("stderr").orEmpty()
                val outLen = bundle.getString("stdout_original_length")?.toIntOrNull() ?: stdout.length
                val errLen = bundle.getString("stderr_original_length")?.toIntOrNull() ?: stderr.length
                val errCode = bundle.getInt("err", -1)
                val errMsg = bundle.getString("errmsg")
                val exitCode = bundle.getInt("exitCode", -1)
                val error = if (errCode != -1 && !errMsg.isNullOrBlank()) {
                    "Termux error ($errCode): $errMsg"
                } else null
                deferred.complete(
                    CommandResult(
                        exitCode = exitCode,
                        stdout = stdout,
                        stderr = stderr,
                        truncated = outLen > stdout.length || errLen > stderr.length,
                        error = error,
                    )
                )
            }
        }
        stopSelf()
        return START_NOT_STICKY
    }
}
