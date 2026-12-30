package dev.mide.app.data.termux

data class TermuxStatus(
    val installed: Boolean = false,
    val permissionGranted: Boolean = false,
    val externalAppsProbeOk: Boolean? = null,
    val realPathAvailable: Boolean = false,
    val version: String? = null,
) {
    val ready: Boolean get() = installed && permissionGranted && realPathAvailable
    val setupIssues: List<String>
        get() = buildList {
            if (!installed) add("Install Termux from F-Droid (the Play Store build is outdated).")
            if (!permissionGranted) add("Grant 'Run commands in Termux environment' in Android Settings → Apps → MIde → Permissions.")
            if (externalAppsProbeOk == false) {
                add("Add 'allow-external-apps = true' to ~/.termux/termux.properties in Termux, then restart Termux.")
            }
            if (!realPathAvailable) {
                add("Select a project folder on internal storage so Termux can reach its real path.")
            }
        }
}

data class CommandResult(
    val exitCode: Int = 0,
    val stdout: String = "",
    val stderr: String = "",
    val truncated: Boolean = false,
    val outputFile: String? = null,
    val error: String? = null,
) {
    val combined: String
        get() = buildString {
            if (stdout.isNotEmpty()) append(stdout.trimEnd('\n'))
            if (stderr.isNotEmpty()) {
                if (isNotEmpty()) append('\n')
                append(stderr.trimEnd('\n'))
            }
            if (error != null) {
                if (isNotEmpty()) append('\n')
                append(error)
            }
        }
}
