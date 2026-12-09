package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.ui.home.HomeScreen
import com.example.ui.home.HomeViewModel
import com.example.ui.i18n.LocalAppStrings
import com.example.ui.i18n.stringsFor
import com.example.ui.player.PlayerScreen
import com.example.ui.player.PlayerViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.studio.StudioScreen
import com.example.ui.studio.StudioViewModel
import com.example.ui.theme.ParsaPlayerTheme

class MainActivity : ComponentActivity() {

    private var externalOpenedUri by mutableStateOf<String?>(null)
    private var openStudioRequested by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            val settingsViewModel: SettingsViewModel = viewModel()
            val homeViewModel: HomeViewModel = viewModel()
            val playerViewModel: PlayerViewModel = viewModel()
            val studioViewModel: StudioViewModel = viewModel()
            val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
            val appStrings = stringsFor(settings.uiLanguage)

            CompositionLocalProvider(
                LocalAppStrings provides appStrings,
                LocalLayoutDirection provides appStrings.layoutDirection
            ) {
                ParsaPlayerTheme(
                    themeMode = settings.themeMode,
                    accentPalette = settings.accentPalette
                ) {
                    val navController = rememberNavController()

                    LaunchedEffect(externalOpenedUri) {
                        val uriStr = externalOpenedUri
                        if (!uriStr.isNullOrBlank()) {
                            externalOpenedUri = null
                            val encoded = Uri.encode(uriStr)
                            navController.navigate("player?uri=$encoded") {
                                launchSingleTop = true
                            }
                        }
                    }

                    LaunchedEffect(openStudioRequested) {
                        if (openStudioRequested) {
                            openStudioRequested = false
                            navController.navigate("studio") {
                                popUpTo("home") { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    }

                    NavHost(
                        navController = navController,
                        startDestination = "home",
                        enterTransition = { fadeIn() },
                        exitTransition = { fadeOut() }
                    ) {
                        composable("home") {
                            HomeScreen(
                                viewModel = homeViewModel,
                                onOpenVideo = { uriString ->
                                    val encoded = Uri.encode(uriString)
                                    navController.navigate("player?uri=$encoded")
                                },
                                onOpenSettings = {
                                    navController.navigate("settings")
                                },
                                onOpenStudio = {
                                    navController.navigate("studio") {
                                        popUpTo("home") { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            )
                        }

                        composable("studio") {
                            StudioScreen(
                                viewModel = studioViewModel,
                                onOpenSettings = {
                                    navController.navigate("settings")
                                },
                                onNavigateHome = {
                                    navController.navigate("home") {
                                        popUpTo("home") { inclusive = false }
                                        launchSingleTop = true
                                    }
                                }
                            )
                        }

                        composable(
                            route = "player?uri={uri}",
                            arguments = listOf(
                                navArgument("uri") {
                                    type = NavType.StringType
                                    defaultValue = ""
                                }
                            )
                        ) { backStackEntry ->
                            val encodedUri = backStackEntry.arguments?.getString("uri").orEmpty()
                            val decodedUri = Uri.decode(encodedUri)
                            PlayerScreen(
                                videoUri = decodedUri,
                                viewModel = playerViewModel,
                                onBack = { navController.popBackStack() },
                                onOpenSettings = { navController.navigate("settings") },
                                onUpdateSubtitleStyle = settingsViewModel::updateSubtitleStyle
                            )
                        }

                        composable("settings") {
                            SettingsScreen(
                                viewModel = settingsViewModel,
                                onBack = { navController.popBackStack() }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_STUDIO, false) == true) {
            openStudioRequested = true
        }
        if (intent?.action == Intent.ACTION_VIEW) {
            val uri = intent.data ?: return
            externalOpenedUri = uri.toString()
        }
    }

    companion object {
        const val EXTRA_OPEN_STUDIO = "extra_open_studio"
    }
}
