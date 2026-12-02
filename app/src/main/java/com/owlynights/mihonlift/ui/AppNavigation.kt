package com.owlynights.mihonlift.ui

import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import android.net.Uri
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.ui.about.AboutScreen
import com.owlynights.mihonlift.ui.compare.CompareScreen
import com.owlynights.mihonlift.ui.debug.EngineTestScreen
import com.owlynights.mihonlift.ui.library.LibraryScreen
import com.owlynights.mihonlift.ui.manga.MangaScreen
import com.owlynights.mihonlift.ui.more.MoreScreen
import com.owlynights.mihonlift.ui.queue.QueueScreen
import com.owlynights.mihonlift.ui.settings.SettingsScreen
import com.owlynights.mihonlift.ui.settings.StorageScreen

object Routes {
    const val HOME = "home"
    const val MANGA = "manga/{source}/{manga}"
    const val COMPARE = "compare/{rel}"
    const val SETTINGS = "settings"
    const val STORAGE = "storage"
    const val ENGINE = "engine"
    const val ABOUT = "about"
    const val LOGS = "logs"
    const val MODELS = "models"

    fun manga(source: String, manga: String) = "manga/${Uri.encode(source)}/${Uri.encode(manga)}"
    fun compare(relPath: String) = "compare/${Uri.encode(relPath)}"
}

private enum class Tab(@androidx.annotation.StringRes val labelRes: Int, val selected: ImageVector, val unselected: ImageVector) {
    LIBRARY(R.string.tab_library, Icons.Filled.CollectionsBookmark, Icons.Outlined.CollectionsBookmark),
    QUEUE(R.string.tab_queue, Icons.Filled.Upload, Icons.Outlined.Upload),
    MORE(R.string.tab_more, Icons.Filled.MoreHoriz, Icons.Outlined.MoreHoriz),
}

@Composable
fun AppNavigation(container: AppContainer) {
    val nav = rememberNavController()
    NavHost(
        navController = nav,
        startDestination = Routes.HOME,
        enterTransition = { slideInHorizontally { it / 6 } + fadeIn() },
        exitTransition = { fadeOut() },
        popEnterTransition = { fadeIn() },
        popExitTransition = { slideOutHorizontally { it / 6 } + fadeOut() },
    ) {
        composable(Routes.HOME) { Home(container, nav) }
        composable(Routes.MANGA) { e ->
            MangaScreen(
                container = container,
                source = e.arguments?.getString("source").orEmpty(),
                manga = e.arguments?.getString("manga").orEmpty(),
                onBack = { nav.popBackStack() },
                onCompare = { nav.navigate(Routes.compare(it)) },
                onModels = { nav.navigate(Routes.MODELS) },
            )
        }
        composable(Routes.COMPARE) { e ->
            CompareScreen(container, e.arguments?.getString("rel").orEmpty(), onBack = { nav.popBackStack() })
        }
        composable(Routes.SETTINGS) { SettingsScreen(container, onBack = { nav.popBackStack() }, onModels = { nav.navigate(Routes.MODELS) }) }
        composable(Routes.STORAGE) { StorageScreen(container, onBack = { nav.popBackStack() }, onModels = { nav.navigate(Routes.MODELS) }) }
        composable(Routes.ENGINE) { EngineTestScreen(container, onBack = { nav.popBackStack() }, onModels = { nav.navigate(Routes.MODELS) }) }
        composable(Routes.MODELS) { com.owlynights.mihonlift.ui.models.ModelsScreen(container, onBack = { nav.popBackStack() }) }
        composable(Routes.ABOUT) { AboutScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.LOGS) { com.owlynights.mihonlift.ui.logs.LogsScreen(container, onBack = { nav.popBackStack() }) }
    }
}

@Composable
private fun Home(container: AppContainer, nav: NavHostController) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val queue by container.db.chapters().observeQueue().collectAsStateWithLifecycle(initialValue = emptyList())
    Scaffold(
        bottomBar = {
            NavigationBar {
                Tab.entries.forEachIndexed { i, t ->
                    val label = stringResource(t.labelRes)
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = { tab = i },
                        icon = {
                            if (t == Tab.QUEUE && queue.isNotEmpty()) {
                                BadgedBox(badge = { androidx.compose.material3.Badge { Text("${queue.size}") } }) {
                                    Icon(if (tab == i) t.selected else t.unselected, label)
                                }
                            } else {
                                Icon(if (tab == i) t.selected else t.unselected, label)
                            }
                        },
                        label = { Text(label) },
                    )
                }
            }
        },
    ) { padding ->
        val m = Modifier.padding(bottom = padding.calculateBottomPadding())
        when (Tab.entries[tab]) {
            Tab.LIBRARY -> LibraryScreen(container, m, onOpenManga = { s, mg -> nav.navigate(Routes.manga(s, mg)) }, onModels = { nav.navigate(Routes.MODELS) })
            Tab.QUEUE -> QueueScreen(container, m)
            Tab.MORE -> MoreScreen(
                container,
                m,
                onSettings = { nav.navigate(Routes.SETTINGS) },
                onStorage = { nav.navigate(Routes.STORAGE) },
                onModels = { nav.navigate(Routes.MODELS) },
                onEngine = { nav.navigate(Routes.ENGINE) },
                onAbout = { nav.navigate(Routes.ABOUT) },
                onLogs = { nav.navigate(Routes.LOGS) },
                onQueue = { tab = Tab.QUEUE.ordinal },
            )
        }
    }
}

@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back)) }
}
