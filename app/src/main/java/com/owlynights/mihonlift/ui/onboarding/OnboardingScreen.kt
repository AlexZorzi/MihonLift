package com.owlynights.mihonlift.ui.onboarding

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
    data class Invalid(val message: String) : FolderCheck
}

/** Persist the permission and check that the tree is (or contains) Mihon's "downloads" folder. */
suspend fun checkPickedFolder(container: AppContainer, uri: Uri): FolderCheck = withContext(Dispatchers.IO) {
    val cr = container.context.contentResolver
    try {
        cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    } catch (e: SecurityException) {
        return@withContext FolderCheck.Invalid("Could not keep access to this folder.")
    }
    val loc = MihonLocation.resolve(container.context, uri)
        ?: return@withContext FolderCheck.Invalid("No \"downloads\" folder inside. Pick Mihon's storage folder (the one that contains downloads, local and autobackup).")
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
                if (pager.currentPage > 0) TextButton(onClick = { go(pager.currentPage - 1) }) { Text("Back") }
            }
            PageDots(count = PAGE_COUNT, current = pager.currentPage)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (pager.currentPage < PAGE_COUNT - 1) {
                    Button(onClick = { go(pager.currentPage + 1) }) {
                        Text(if (pager.currentPage == PAGE_COUNT - 2) "Continue" else "Next")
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
        Text("Welcome to MihonLift", style = MaterialTheme.typography.displaySmall)
        Text(
            "Sharper pages for the manga you download in Mihon, made right on your phone.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(24.dp))
        StepCard(
            icon = Icons.Outlined.Info,
            title = "Unofficial app",
            body = "MihonLift is an independent project. It is not made by, affiliated with, or endorsed by " +
                "Mihon or its developers. Please report MihonLift problems to MihonLift, not to the Mihon team.",
        ) {}
        StepCard(
            icon = Icons.Outlined.CloudOff,
            title = "Works offline, no server",
            body = "Every page is upscaled on your phone with built-in models. There is no MihonLift server or account, " +
                "and your manga never leaves the device. The internet is only used for library covers, " +
                "checking for app updates and, if you allow it, anonymous statistics.",
        ) {}
    }
}

@Composable
private fun HowItWorksPage() {
    PageColumn {
        PageHeader(Icons.Outlined.AutoAwesome, "How it works", "Mihon keeps working exactly as before. MihonLift only improves the downloaded pages.")
        HowStep(1, Icons.Outlined.Folder, "You give MihonLift access to Mihon's storage folder.")
        HowStep(2, Icons.Outlined.CollectionsBookmark, "It finds the chapters Mihon has downloaded.")
        HowStep(3, Icons.Outlined.AutoAwesome, "An upscaling model sharpens every page on your phone's GPU or NPU. Nothing is uploaded.")
        HowStep(4, Icons.Outlined.Restore, "Pages are written back in place, so Mihon simply shows the sharper version. Originals are kept, so you can undo it.")
        HowStep(5, Icons.Outlined.BatteryChargingFull, "It runs in the background, by default only while charging.")
    }
}

@Composable
private fun OpenSourcePage() {
    val uri = LocalUriHandler.current
    PageColumn {
        PageHeader(Icons.Outlined.Code, "Open source", "MihonLift is open source: anyone can read, check and improve its code.")
        StepCard(icon = Icons.Outlined.Code, title = "Source code", body = Links.SOURCE_CODE.removePrefix("https://")) {
            OutlinedButton(onClick = { uri.openUri(Links.SOURCE_CODE) }, modifier = Modifier.padding(top = 4.dp)) {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp))
                Text("View on GitHub", Modifier.padding(start = 8.dp))
            }
        }
        StepCard(
            icon = Icons.Outlined.Groups,
            title = "Built on open source",
            body = "Upscaling runs on ncnn, with the Real-CUGAN, Real-ESRGAN, waifu2x and SPAN models. " +
                "Full credits and licenses are in More › About.",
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
            "Help improve MihonLift",
            "Anonymous usage statistics and crash reports show which phones and settings work well, so problems get fixed faster.",
        )
        StatusLine(Icons.Outlined.Lock, "Never sent: your manga, titles, file names or pages.", MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        ChoiceCard(
            selected = enabled,
            title = "Share anonymous statistics",
            body = "Recommended. You can change this any time in Settings › Privacy.",
        ) { scope.launch { container.settings.setAnalyticsEnabled(true) } }
        ChoiceCard(
            selected = !enabled,
            title = "Don't share",
            body = "Nothing is collected.",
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
        Text("Support MihonLift", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Text(
            "MihonLift is free and has no ads. If it makes your manga look better, a small donation helps keep it going. Thank you!",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(28.dp))
        DonationButtons(onOpen = { uri.openUri(it) })
        Text(
            "Completely optional. The links are also in More › About.",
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
            Text("Buy me a coffee on Ko-fi", Modifier.padding(start = 8.dp))
        }
        FilledTonalButton(onClick = { onOpen(Links.PAYPAL) }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Icon(Icons.Filled.Favorite, null, Modifier.size(20.dp), tint = HeartRed)
            Text("Donate with PayPal", Modifier.padding(start = 8.dp))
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
            Icon(icon, contentDescription = "Step $number", tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(22.dp))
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
        PageHeader(Icons.Outlined.Tune, "Set up", "A few quick things and you're ready.")

        StepCard(
            icon = Icons.Outlined.Folder,
            title = "Mihon storage folder",
            body = "In Mihon: More › Settings › Data and storage › Storage location. Pick that same folder here " +
                "(it contains downloads, local and autobackup).",
        ) {
            when (val c = check) {
                is FolderCheck.Ok -> StatusLine(Icons.Filled.CheckCircle, "\"${c.rootName}\" — downloads found", MaterialTheme.colorScheme.tertiary)
                is FolderCheck.Invalid -> StatusLine(Icons.Outlined.Warning, c.message, MaterialTheme.colorScheme.error)
                FolderCheck.None -> Unit
            }
            Button(onClick = { picker.launch(null) }, modifier = Modifier.padding(top = 8.dp)) {
                Text(if (check is FolderCheck.Ok) "Pick another folder" else "Select a folder")
            }
        }

        previous?.let { prev ->
            val found = buildList {
                if (prev.backedUpChapters > 0) add("${prev.backedUpChapters} chapters with saved originals")
                if (prev.settingsCopy != null) {
                    add("settings from " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(prev.savedAt)))
                }
            }.joinToString(" and ")
            StepCard(
                icon = Icons.Outlined.History,
                title = "Welcome back",
                body = "This folder was used by MihonLift before: $found. Chapters it already upscaled are " +
                    "recognized, and their originals can still be restored.",
            ) {
                if (prev.settingsCopy != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Restore my settings", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Model, output, backups and background settings. Replaces the backup choice below.",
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
            title = "Keep the originals",
            body = (check as? FolderCheck.Ok)?.let {
                if (it.pickedStorageRoot) {
                    "Before a page is overwritten, the original is copied to \"${BackupStore.DIR_NAME}\" next to downloads. Mihon never looks there. You can restore them any time."
                } else {
                    "You picked the downloads folder itself, so originals are kept in MihonLift's own storage (lost if the app is uninstalled)."
                }
            } ?: "Before a page is overwritten, the original is copied to \"${BackupStore.DIR_NAME}\" next to downloads. You can restore them any time.",
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Back up originals", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(checked = settings?.backups ?: true, onCheckedChange = { v -> scope.launch { container.settings.setBackups(v) } })
            }
            if (settings?.backups == false) {
                StatusLine(Icons.Outlined.Warning, "Without backups the original pages are lost for good.", MaterialTheme.colorScheme.error)
            }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            StepCard(icon = Icons.Outlined.Notifications, title = "Notifications", body = "Shows progress while chapters are upscaled in the background.") {
                if (notificationsGranted) {
                    StatusLine(Icons.Filled.CheckCircle, "Allowed", MaterialTheme.colorScheme.tertiary)
                } else {
                    OutlinedButton(onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow notifications") }
                }
            }
        }

        val batteryExempt = rememberBatteryExempt()
        StepCard(
            icon = Icons.Outlined.BatterySaver,
            title = "Background upscaling",
            body = "Lets upscaling run in the background without Android pausing it every ~10 minutes. " +
                "Recommended. You can change it later in Settings › Background.",
        ) {
            if (batteryExempt) {
                StatusLine(Icons.Filled.CheckCircle, "Unrestricted", MaterialTheme.colorScheme.tertiary)
            } else {
                OutlinedButton(onClick = { openBatteryExemption(context, false) }) { Text("Allow unrestricted background") }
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
        ) { Text(if (starting) "Starting…" else "Get started") }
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
