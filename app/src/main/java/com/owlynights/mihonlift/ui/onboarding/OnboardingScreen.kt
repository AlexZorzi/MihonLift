package com.owlynights.mihonlift.ui.onboarding

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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

@Composable
fun OnboardingScreen(container: AppContainer) {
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

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
    ) {
        Icon(Icons.Outlined.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(16.dp))
        Text("Welcome!", style = MaterialTheme.typography.displaySmall)
        Text(
            "MihonLift upscales the chapters you downloaded in Mihon, on your device, and writes them back in place. " +
                "Mihon itself is not changed: it simply shows the sharper pages.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
        Spacer(Modifier.height(24.dp))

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

        Spacer(Modifier.height(24.dp))
        Button(
            onClick = {
                val ok = check as? FolderCheck.Ok ?: return@Button
                scope.launch {
                    container.settings.setTreeUri(ok.uri.toString())
                    container.invalidateLocation()
                    container.settings.setOnboardingDone(true)
                    container.scanNow()
                }
            },
            enabled = check is FolderCheck.Ok,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text("Get started") }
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
