package dev.mide.app.data.termux

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.ProjectAccessException
import dev.mide.app.data.fs.ProjectFileRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Binds to Termux via the official RUN_COMMAND intent. Requires Termux >= 0.109. */
@Singleton
class TermuxBridge @Inject constructor(
    private val context: Context,
    private val files: ProjectFileRepository,
) {
    companion object {
        const val TERMUX_PACKAGE = "com.termux"
        const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
        const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
        const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
        const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        const val EXTRA_STDIN = "com.termux.RUN_COMMAND_STDIN"
        const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
        const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"
        const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
        const val EXTRA_RESULT_DIRECTORY = "com.termux.RUN_COMMAND_RESULT_DIRECTORY"
        const val RUN_COMMAND_PERMISSION = "com.termux.permission.RUN_COMMAND"
        const val DEFAULT_TIMEOUT_MS = 60_000L
    }

    fun isInstalled(): Boolean = try {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(TERMUX_PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(TERMUX_PACKAGE, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun isPermissionGranted(): Boolean =
        ContextCompat.checkSelfPermission(context, RUN_COMMAND_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun status(project: ProjectEntity?, probeOk: Boolean? = null): TermuxStatus {
        val version = try {
            val pm = context.packageManager
            @Suppress("DEPRECATION")
            pm.getPackageInfo(TERMUX_PACKAGE, 0).versionName
        } catch (_: Exception) {
            null
        }
        return TermuxStatus(
            installed = isInstalled(),
            permissionGranted = isPermissionGranted(),
            externalAppsProbeOk = probeOk,
            realPathAvailable = project?.realPath != null,
            version = version,
        )
    }

    /**
     * Validates every command in a shell line, not just the first token. Rejects shell
     * operators, substitutions and redirections so `ls; curl evil` cannot bypass the allowlist.
     */
    fun isCommandAllowed(command: String, allowlist: Set<String>): Boolean {
        val segments = splitCommands(command) ?: return false
        if (segments.isEmpty()) return false
        return segments.all { segment ->
            val executable = segment.trim()
                .split(Regex("\\s+"))
                .firstOrNull { token -> !token.contains('=') }
                ?.substringAfterLast('/')
                ?: return@all false
            executable in allowlist
        }
    }

    /** Returns null when dangerous shell syntax is present, otherwise the simple command segments. */
    private fun splitCommands(command: String): List<String>? {
        val segments = mutableListOf<String>()
        val current = StringBuilder()
        var single = false
        var double = false
        var escaped = false
        var i = 0
        while (i < command.length) {
            val c = command[i]
            if (escaped) {
                current.append(c)
                escaped = false
                i++
                continue
            }
            if (c == '\\' && !single) {
                escaped = true
                i++
                continue
            }
            when {
                single -> {
                    if (c == '\'') single = false else current.append(c)
                }
                double -> {
                    when (c) {
                        '"' -> double = false
                        '$', '`' -> return null // no expansion inside double quotes
                        else -> current.append(c)
                    }
                }
                c == '\'' -> single = true
                c == '"' -> double = true
                c == '\n' || c == '\r' || c == '`' || c == '$' || c == '<' || c == '>' -> return null
                c == ';' || c == '|' || c == '&' -> {
                    if (i + 1 < command.length && command[i + 1] == c) i++
                    segments += current.toString()
                    current.clear()
                }
                else -> current.append(c)
            }
            i++
        }
        if (single || double || escaped) return null
        segments += current.toString()
        return segments.map { it.trim() }.filter { it.isNotEmpty() }
    }

    suspend fun probe(project: ProjectEntity): CommandResult =
        execute(project, "echo mide-termux-ok", timeoutMs = 12_000L)

    suspend fun execute(
        project: ProjectEntity,
        command: String,
        stdin: String? = null,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): CommandResult = withContext(Dispatchers.IO) {
        if (!isInstalled()) {
            return@withContext CommandResult(exitCode = -1, error = "Termux is not installed")
        }
        if (!isPermissionGranted()) {
            return@withContext CommandResult(
                exitCode = -1,
                error = "Permission '$RUN_COMMAND_PERMISSION' is not granted to MIde",
            )
        }
        val workdir = try {
            files.requireRealPath(project)
        } catch (e: ProjectAccessException) {
            return@withContext CommandResult(exitCode = -1, error = e.message)
        }
        if (!File(workdir).isDirectory) {
            return@withContext CommandResult(exitCode = -1, error = "Project directory not found: $workdir")
        }

        val executionId = PluginResultsService.nextExecutionId()
        val deferred = CompletableDeferred<CommandResult>()
        PluginResultsService.pendingResults[executionId] = deferred

        val resultIntent = Intent(context, PluginResultsService::class.java).apply {
            action = PluginResultsService.ACTION_RESULT
            putExtra(PluginResultsService.EXTRA_EXECUTION_ID, executionId)
        }
        val flags = PendingIntent.FLAG_ONE_SHOT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pendingIntent = PendingIntent.getService(context, executionId, resultIntent, flags)

        val intent = Intent().apply {
            setClassName(TERMUX_PACKAGE, RUN_COMMAND_SERVICE)
            action = ACTION_RUN_COMMAND
            putExtra(EXTRA_COMMAND_PATH, "\$PREFIX/bin/bash")
            putExtra(EXTRA_ARGUMENTS, arrayOf("-lc", command))
            putExtra(EXTRA_WORKDIR, workdir)
            putExtra(EXTRA_BACKGROUND, true)
            putExtra(EXTRA_COMMAND_LABEL, "MIde")
            putExtra(EXTRA_RESULT_DIRECTORY, "$workdir/.mide/results")
            if (!stdin.isNullOrEmpty()) putExtra(EXTRA_STDIN, stdin)
            putExtra(EXTRA_PENDING_INTENT, pendingIntent)
        }

        try {
            try {
                context.startService(intent)
            } catch (_: IllegalStateException) {
                context.startForegroundService(intent)
            }
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: Exception) {
            PluginResultsService.pendingResults.remove(executionId)
            CommandResult(
                exitCode = -1,
                error = "Termux command timed out or failed: ${e.message}. " +
                    "Check that allow-external-apps=true is set in ~/.termux/termux.properties.",
            )
        }
    }
}
