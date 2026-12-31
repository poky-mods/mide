package dev.mide.app.navigation

import android.content.Intent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.mide.app.ui.agent.AgentScreen
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mide.app.data.auth.GitHubAuthManager
import dev.mide.app.data.settings.AppPreferences
import dev.mide.app.data.settings.EditorPrefs
import kotlinx.coroutines.launch
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import javax.inject.Inject
import dev.mide.app.theme.MIdeTheme
import dev.mide.app.ui.AppState
import dev.mide.app.ui.code.CodeScreen
import dev.mide.app.ui.git.GitScreen
import dev.mide.app.ui.projects.ProjectsScreen
import dev.mide.app.ui.settings.SettingsScreen
import dev.mide.app.ui.terminal.TerminalScreen
import kotlinx.coroutines.flow.SharedFlow

object Routes {
    const val PROJECTS = "projects"
    const val CODE = "code"
    const val AGENT = "agent"
    const val GIT = "git"
    const val SETTINGS = "settings"
}

private data class Dest(val route: String, val label: String, val icon: @Composable () -> Unit)

@HiltViewModel
class AppNavVm @Inject constructor(
    val prefs: AppPreferences,
    val appState: AppState,
    val auth: GitHubAuthManager,
) : ViewModel()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNav(authRedirects: SharedFlow<Intent>) {
    val shellVm: AppNavVm = hiltViewModel()
    val editorPrefs by shellVm.prefs.editorPrefs.collectAsStateWithLifecycle(EditorPrefs())

    val context = LocalContext.current
    LaunchedEffect(authRedirects) {
        authRedirects.collect { intent ->
            val response = AuthorizationResponse.fromIntent(intent)
            val exception = AuthorizationException.fromIntent(intent)
            if (response != null) {
                runCatching { shellVm.auth.handleAuthorizationResponse(response) }
                    .onFailure { android.widget.Toast.makeText(context, it.message, android.widget.Toast.LENGTH_LONG).show() }
            } else if (exception != null) {
                android.widget.Toast.makeText(
                    context,
                    shellVm.auth.handleAuthorizationError(exception),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
    MIdeTheme(mode = editorPrefs.themeMode) {
        val nav = rememberNavController()
        val appState = shellVm.appState
        val terminalOpen by appState.terminalOpen.collectAsState(false)
        val wide = LocalConfiguration.current.screenWidthDp >= 760
        val backStack by nav.currentBackStackEntryAsState()
        val current = backStack?.destination?.route ?: Routes.PROJECTS

        val destinations = listOf(
            Dest(Routes.PROJECTS, "Projects") { Icon(Icons.Filled.FolderOpen, null) },
            Dest(Routes.CODE, "Code") { Icon(Icons.Filled.Code, null) },
            Dest(Routes.AGENT, "AI") { Icon(Icons.Filled.ChatBubble, null) },
            Dest(Routes.GIT, "Git") { Icon(Icons.Filled.Merge, null) },
        )

        if (wide) {
            Row(Modifier.fillMaxSize()) {
                NavigationRail {
                    destinations.forEach { d ->
                        NavigationRailItem(
                            selected = current == d.route,
                            onClick = { nav.navigate(d.route) { launchSingleTop = true } },
                            icon = d.icon,
                            label = { Text(d.label) },
                        )
                    }
                    NavigationRailItem(
                        selected = current == Routes.SETTINGS,
                        onClick = { nav.navigate(Routes.SETTINGS) { launchSingleTop = true } },
                        icon = { Icon(Icons.Filled.Settings, null) },
                        label = { Text("Settings") },
                    )
                    NavigationRailItem(
                        selected = false,
                        onClick = { appState.openTerminal() },
                        icon = { Icon(Icons.Filled.Terminal, null) },
                        label = { Text("Shell") },
                    )
                }
                Box(Modifier.weight(1f)) {
                    NavGraph(nav, appState)
                }
            }
        } else {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text(titleFor(current)) },
                        actions = {
                            IconButton(onClick = { appState.openTerminal() }) {
                                Icon(Icons.Filled.Terminal, contentDescription = "Terminal")
                            }
                            IconButton(onClick = { nav.navigate(Routes.SETTINGS) { launchSingleTop = true } }) {
                                Icon(Icons.Filled.Settings, contentDescription = "Settings")
                            }
                        },
                    )
                },
                bottomBar = {
                    NavigationBar {
                        destinations.forEach { d ->
                            NavigationBarItem(
                                selected = current == d.route,
                                onClick = { nav.navigate(d.route) { launchSingleTop = true } },
                                icon = d.icon,
                                label = { Text(d.label) },
                            )
                        }
                    }
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding)) {
                    NavGraph(nav, appState)
                }
            }
        }

        if (terminalOpen) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(onDismissRequest = { appState.closeTerminal() }, sheetState = sheetState) {
                TerminalScreen(onClose = { appState.closeTerminal() }, appState = appState)
            }
        }
    }
}

private fun titleFor(route: String): String = when (route) {
    Routes.PROJECTS -> "Projects"
    Routes.CODE -> "Code"
    Routes.AGENT -> "AI Agent"
    Routes.GIT -> "Git / GitHub"
    Routes.SETTINGS -> "Settings"
    else -> "MIde"
}

@Composable
private fun NavGraph(
    nav: NavHostController,
    appState: AppState,
) {
    NavHost(navController = nav, startDestination = Routes.PROJECTS) {
        composable(Routes.PROJECTS) {
            ProjectsScreen(
                onProjectOpened = { nav.navigate(Routes.CODE) { launchSingleTop = true } },
                onManageAccounts = { nav.navigate(Routes.GIT) { launchSingleTop = true } },
            )
        }
        composable(Routes.CODE) {
            CodeScreen(
                appState = appState,
                onOpenAgent = { nav.navigate(Routes.AGENT) { launchSingleTop = true } },
            )
        }
        composable(Routes.AGENT) {
            AgentScreen(
                appState = appState,
                onOpenCode = { nav.navigate(Routes.CODE) { launchSingleTop = true } },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) { launchSingleTop = true } },
            )
        }
        composable(Routes.GIT) {
            GitScreen()
        }
        composable(Routes.SETTINGS) {
            SettingsScreen()
        }
    }
}
