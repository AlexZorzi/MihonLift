package com.owlynights.mihonlift.ui.onboarding

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import com.owlynights.mihonlift.Links
import com.owlynights.mihonlift.R
import com.owlynights.mihonlift.ui.components.openBatteryExemption
import com.owlynights.mihonlift.ui.components.rememberBatteryExempt
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.owlynights.mihonlift.AppContainer
import com.owlynights.mihonlift.storage.BackupStore
import com.owlynights.mihonlift.storage.MihonLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Folder picking result, shared with Settings > Change folder. */
sealed interface FolderCheck {
    data object None : FolderCheck
    data class Ok(val uri: Uri, val rootName: String, val pickedStorageRoot: Boolean) : FolderCheck
    data class Invalid(@androidx.annotation.StringRes val reason: Int) : FolderCheck
}

/** Persist the permission and check that the tree is (or contains) Mihon's "downloads" folder. */
suspend fun checkPickedFolder(container: AppContainer, uri: Uri): FolderCheck = withContext(Dispatchers.IO) {
    val cr = container.context.contentResolver
    try {
        cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    } catch (e: SecurityException) {
        return@withContext FolderCheck.Invalid(R.string.folder_no_access)
    }
    val loc = MihonLocation.resolve(container.context, uri)
        ?: return@withContext FolderCheck.Invalid(R.string.folder_no_downloads)
    FolderCheck.Ok(uri, loc.root.name, loc.pickedStorageRoot)
}

@Composable
fun rememberFolderPicker(onPicked: (Uri) -> Unit) =
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) onPicked(uri) }

private const val PAGE_COUNT = 6

/**
 * First-run flow: welcome + "unofficial" notice, how it works, open source, analytics choice,
 * support, then [SetupPage] (folder, backups, notifications) which finishes onboarding.
 */
@Composable
fun OnboardingScreen(container: AppContainer, onFinished: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { PAGE_COUNT }
    fun go(page: Int) = scope.launch { pager.animateScrollToPage(page.coerceIn(0, PAGE_COUNT - 1)) }

    BackHandler(enabled = pager.currentPage > 0) { go(pager.currentPage - 1) }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        HorizontalPager(state = pager, modifier = Modifier.weight(1f), verticalAlignment = Alignment.Top) { page ->
            when (page) {
                0 -> WelcomePage()
                1 -> HowItWorksPage()
                2 -> OpenSourcePage()
                3 -> AnalyticsPage(container)
                4 -> SupportPage()
                else -> SetupPage(container, onFinished)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                if (pager.currentPage > 0) TextButton(onClick = { go(pager.currentPage - 1) }) { Text(stringResource(R.string.action_back)) }
            }
            PageDots(count = PAGE_COUNT, current = pager.currentPage)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (pager.currentPage < PAGE_COUNT - 1) {
                    Button(onClick = { go(pager.currentPage + 1) }) {
                        Text(stringResource(if (pager.currentPage == PAGE_COUNT - 2) R.string.action_continue else R.string.action_next))
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomePage() {
    PageColumn {
        Box(
            Modifier.size(96.dp).clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.matchParentSize())
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.matchParentSize())
        }
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.displaySmall)
        Text(
            stringResource(R.string.welcome_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(24.dp))
        StepCard(
            icon = Icons.Outlined.Info,
            title = stringResource(R.string.welcome_unofficial_title),
            body = stringResource(R.string.welcome_unofficial_text),
        ) {}
        StepCard(
            icon = Icons.Outlined.CloudOff,
            title = stringResource(R.string.welcome_offline_title),
            body = stringResource(R.string.welcome_offline_text),
        ) {}
    }
}

@Composable
private fun HowItWorksPage() {
    PageColumn {
        PageHeader(Icons.Outlined.AutoAwesome, stringResource(R.string.how_title), stringResource(R.string.how_subtitle))
        HowStep(1, Icons.Outlined.Folder, stringResource(R.string.how_step_1))
        HowStep(2, Icons.Outlined.CollectionsBookmark, stringResource(R.string.how_step_2))
        HowStep(3, Icons.Outlined.AutoAwesome, stringResource(R.string.how_step_3))
        HowStep(4, Icons.Outlined.Restore, stringResource(R.string.how_step_4))
        HowStep(5, Icons.Outlined.BatteryChargingFull, stringResource(R.string.how_step_5))
    }
}

@Composable
private fun OpenSourcePage() {
    val uri = LocalUriHandler.current
    PageColumn {
        PageHeader(Icons.Outlined.Code, stringResource(R.string.oss_title), stringResource(R.string.oss_subtitle))
        StepCard(icon = Icons.Outlined.Code, title = stringResource(R.string.about_source_code), body = Links.SOURCE_CODE.removePrefix("https://")) {
            OutlinedButton(onClick = { uri.openUri(Links.SOURCE_CODE) }, modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp))
                Text(stringResource(R.string.oss_view_github), Modifier.padding(start = 8.dp))
            }
        }
        StepCard(
            icon = Icons.Outlined.Groups,
            title = stringResource(R.string.oss_built_on_title),
            body = stringResource(R.string.oss_built_on_text),
        ) {}
    }
}

@Composable
private fun AnalyticsPage(container: AppContainer) {
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    val enabled = settings?.analyticsEnabled ?: true
    PageColumn {
        PageHeader(
            Icons.Outlined.Insights,
            stringResource(R.string.analytics_title),
            stringResource(R.string.analytics_text),
        )
        StatusLine(Icons.Outlined.Lock, stringResource(R.string.analytics_never_sent), MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        ChoiceCard(
            selected = enabled,
            title = stringResource(R.string.setting_analytics),
            body = stringResource(R.string.analytics_share_text),
        ) { scope.launch { container.settings.setAnalyticsEnabled(true) } }
        ChoiceCard(
            selected = !enabled,
            title = stringResource(R.string.analytics_dont_share),
            body = stringResource(R.string.analytics_dont_share_text),
        ) { scope.launch { container.settings.setAnalyticsEnabled(false) } }
    }
}

@Composable
private fun SupportPage() {
    val uri = LocalUriHandler.current
    PageColumn(horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        Icon(Icons.Filled.Favorite, null, tint = HeartRed, modifier = Modifier.size(88.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.support_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            stringResource(R.string.support_text),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(28.dp))
        DonationButtons(onOpen = { uri.openUri(it) })
        Text(
            stringResource(R.string.support_optional),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

/** Ko-fi + PayPal buttons, shared with the About screen. */
@Composable
fun DonationButtons(onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = { onOpen(Links.KOFI) }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Icon(Icons.Outlined.LocalCafe, null, Modifier.size(20.dp))
            Text(stringResource(R.string.support_kofi), Modifier.padding(start = 8.dp))
        }
        FilledTonalButton(onClick = { onOpen(Links.PAYPAL) }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Icon(Icons.Filled.Favorite, null, Modifier.size(20.dp), tint = HeartRed)
            Text(stringResource(R.string.support_paypal), Modifier.padding(start = 8.dp))
        }
    }
}

val HeartRed = Color(0xFFE5245E)

@Composable
private fun PageColumn(
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = horizontalAlignment,
        content = content,
    )
}

@Composable
private fun PageHeader(icon: ImageVector, title: String, body: String) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
    Spacer(Modifier.height(16.dp))
    Text(title, style = MaterialTheme.typography.headlineMedium)
    Text(
        body,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
    )
}

@Composable
private fun HowStep(number: Int, icon: ImageVector, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = stringResource(R.string.how_step_number, number), tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(22.dp))
        }
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
    }
}

@Composable
private fun ChoiceCard(selected: Boolean, title: String, body: String, onSelect: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .selectable(selected = selected, onClick = onSelect, role = Role.RadioButton),
        colors = CardDefaults.cardColors(containerColor = if (selected) cs.secondaryContainer else cs.surfaceContainerHigh),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null)
            Column(Modifier.padding(start = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun PageDots(count: Int, current: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(count) { i ->
            val active = i == current
            Box(
                Modifier.size(width = if (active) 18.dp else 8.dp, height = 8.dp).clip(CircleShape)
                    .background(if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
            )
        }
    }
}

/** Last step of the first-run flow: folder, backups, notifications. */
@Composable
private fun SetupPage(container: AppContainer, onFinished: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    var check by remember { mutableStateOf<FolderCheck>(FolderCheck.None) }
    var notificationsGranted by remember {
        mutableStateOf(
            Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { notificationsGranted = it }
    val picker = rememberFolderPicker { uri -> scope.launch { check = checkPickedFolder(container, uri) } }
    // Data an earlier installation left in the picked folder (settings copy, backups).
    var previous by remember { mutableStateOf<AppContainer.PreviousInstall?>(null) }
    var restoreSettings by remember { mutableStateOf(true) }
    LaunchedEffect(check) {
        previous = (check as? FolderCheck.Ok)?.let { container.previousInstall(it.uri) }
    }

    PageColumn {
        PageHeader(Icons.Outlined.Tune, stringResource(R.string.setup_title), stringResource(R.string.setup_subtitle))

        StepCard(
            icon = Icons.Outlined.Folder,
            title = stringResource(R.string.setting_folder),
            body = stringResource(R.string.setup_folder_text),
        ) {
            when (val c = check) {
                is FolderCheck.Ok -> StatusLine(Icons.Filled.CheckCircle, stringResource(R.string.setup_folder_ok, c.rootName), MaterialTheme.colorScheme.tertiary)
                is FolderCheck.Invalid -> StatusLine(Icons.Outlined.Warning, stringResource(c.reason), MaterialTheme.colorScheme.error)
                FolderCheck.None -> Unit
            }
            Button(onClick = { picker.launch(null) }, modifier = Modifier.padding(top = 8.dp)) {
                Text(stringResource(if (check is FolderCheck.Ok) R.string.setup_pick_another else R.string.setup_select_folder))
            }
        }

        previous?.let { prev ->
            val parts = buildList {
                if (prev.backedUpChapters > 0) add(pluralStringResource(R.plurals.welcome_back_chapters, prev.backedUpChapters, prev.backedUpChapters))
                if (prev.settingsCopy != null) {
                    add(stringResource(R.string.welcome_back_settings, java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(prev.savedAt))))
                }
            }
            val found = if (parts.size == 2) stringResource(R.string.list_two, parts[0], parts[1]) else parts.joinToString()
            StepCard(
                icon = Icons.Outlined.History,
                title = stringResource(R.string.welcome_back_title),
                body = stringResource(R.string.welcome_back_text, found),
            ) {
                if (prev.settingsCopy != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.welcome_back_restore), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.welcome_back_restore_text),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = restoreSettings, onCheckedChange = { restoreSettings = it })
                    }
                }
            }
        }

        StepCard(
            icon = Icons.Outlined.Restore,
            title = stringResource(R.string.setup_backups_title),
            body = (check as? FolderCheck.Ok)?.let {
                if (it.pickedStorageRoot) {
                    stringResource(R.string.setup_backups_text_root, BackupStore.DIR_NAME)
                } else {
                    stringResource(R.string.setup_backups_text_downloads)
                }
            } ?: stringResource(R.string.setup_backups_text, BackupStore.DIR_NAME),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.setting_backups), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = settings?.backups ?: true, onCheckedChange = { v -> scope.launch { container.settings.setBackups(v) } })
            }
            if (settings?.backups == false) {
                StatusLine(Icons.Outlined.Warning, stringResource(R.string.setup_backups_off_warning), MaterialTheme.colorScheme.error)
            }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            StepCard(icon = Icons.Outlined.Notifications, title = stringResource(R.string.setup_notifications_title), body = stringResource(R.string.setup_notifications_text)) {
                if (notificationsGranted) {
                    StatusLine(Icons.Filled.CheckCircle, stringResource(R.string.setup_allowed), MaterialTheme.colorScheme.tertiary)
                } else {
                    OutlinedButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text(stringResource(R.string.setup_allow_notifications)) }
                }
            }
        }

        val batteryExempt = rememberBatteryExempt()
        StepCard(
            icon = Icons.Outlined.BatterySaver,
            title = stringResource(R.string.setup_background_title),
            body = stringResource(R.string.setup_background_text),
        ) {
            if (batteryExempt) {
                StatusLine(Icons.Filled.CheckCircle, stringResource(R.string.setup_unrestricted), MaterialTheme.colorScheme.tertiary)
            } else {
                OutlinedButton(onClick = { openBatteryExemption(context, false) }) { Text(stringResource(R.string.setup_allow_unrestricted)) }
            }
        }

        Spacer(Modifier.height(24.dp))
        var starting by remember { mutableStateOf(false) }
        Button(
            onClick = {
                val ok = check as? FolderCheck.Ok ?: return@Button
                starting = true
                // Restore before onboardingDone: the folder's settings copy is only overwritten after.
                val copy = previous?.settingsCopy?.takeIf { restoreSettings }
                scope.launch {
                    runCatching { container.completeOnboarding(ok.uri, copy) }
                        .onFailure { android.util.Log.e("Onboarding", "Get started failed", it) }
                    // Switch to the library explicitly, without waiting for the settings flow.
                    onFinished()
                    starting = false
                }
            },
            enabled = check is FolderCheck.Ok && !starting,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text(stringResource(if (starting) R.string.notif_starting else R.string.setup_get_started)) }
    }
}

@Composable
private fun StepCard(icon: ImageVector, title: String, body: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
            }
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    }
}

@Composable
private fun StatusLine(icon: ImageVector, text: String, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, modifier = Modifier.padding(start = 8.dp))
    }
}
