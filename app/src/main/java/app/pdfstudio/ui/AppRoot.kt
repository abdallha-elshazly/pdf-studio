package app.pdfstudio.ui

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun AppRoot(pending: MutableStateFlow<Uri?>) {
    val settingsVm: SettingsViewModel = hiltViewModel()
    val theme by settingsVm.settings.theme.collectAsState()
    PdfTheme(theme) {
        val nav = rememberNavController()
        val incoming by pending.collectAsState()
        LaunchedEffect(incoming) {
            incoming?.let {
                nav.navigate(Routes.viewer(it.toString()))
                pending.value = null
            }
        }
        NavHost(navController = nav, startDestination = "main") {
            composable("main") {
                MainScreen(
                    openViewer = { nav.navigate(Routes.viewer(it)) },
                    openTool = { nav.navigate(it) },
                )
            }
            composable(
                Routes.VIEWER,
                arguments = listOf(navArgument("u") { type = NavType.StringType })
            ) { ViewerScreen(onBack = { nav.popBackStack() }) }
            composable(Routes.MERGE) { MergeScreen({ nav.popBackStack() }, { nav.navigate(Routes.viewer(it)) }) }
            composable(Routes.SPLIT) { SplitScreen({ nav.popBackStack() }, { nav.navigate(Routes.viewer(it)) }) }
            composable(Routes.PAGES) { PagesScreen({ nav.popBackStack() }, { nav.navigate(Routes.viewer(it)) }) }
            composable(Routes.COMPRESS) { CompressScreen({ nav.popBackStack() }, { nav.navigate(Routes.viewer(it)) }) }
            composable(Routes.SIGN) { SignScreen({ nav.popBackStack() }, { nav.navigate(Routes.viewer(it)) }) }
            composable(Routes.PASSWORD) { PasswordScreen({ nav.popBackStack() }, { nav.navigate(Routes.viewer(it)) }) }
        }
    }
}
