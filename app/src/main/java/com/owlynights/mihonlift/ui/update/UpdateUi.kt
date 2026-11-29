package com.owlynights.mihonlift.ui.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.owlynights.mihonlift.ui.components.TextPreference
import com.owlynights.mihonlift.ui.components.formatBytes
import com.owlynights.mihonlift.update.UpdateState
import com.owlynights.mihonlift.update.Updates

/** "Check for updates" row; the dialog follows [Updates.state] (check, download, install). */
@Composable
fun UpdatePreference() {
    val state by Updates.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val subtitle = when (val s = state) {
        is UpdateState.Available -> "Version ${s.release.version} is available"
        is UpdateState.Downloading -> "Downloading ${s.release.version}…"
        is UpdateState.ReadyToInstall -> "Version ${s.release.version} is ready to install"
        else -> "You have version ${Updates.currentVersion}"
    }
    TextPreference("Check for updates", subtitle = subtitle, icon = Icons.Outlined.SystemUpdate, onClick = {
        if (state is UpdateState.Idle || state is UpdateState.UpToDate || state is UpdateState.Failed) Updates.check()
        open = true
    })
    if (open) UpdateDialog(state, onClose = {
        open = false
        Updates.dismiss()
    })
}

@Composable
private fun UpdateDialog(state: UpdateState, onClose: () -> Unit) {
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    var canInstall by remember { mutableStateOf(Updates.canInstall(context)) }
    // Coming back from Android's "Install unknown apps" screen.
    LifecycleResumeEffect(Unit) {
        canInstall = Updates.canInstall(context)
        onPauseOrDispose { }
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    AlertDialog(
        onDismissRequest = onClose,
        title = {
            Text(
                when (state) {
                    is UpdateState.Available, is UpdateState.Downloading, is UpdateState.ReadyToInstall, is UpdateState.Installing -> "Update available"
                    is UpdateState.UpToDate -> "Up to date"
                    is UpdateState.Failed -> "Update"
                    else -> "Checking for updates"
                },
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                when (state) {
                    UpdateState.Idle, UpdateState.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    UpdateState.UpToDate -> Text("You have the latest version (${Updates.currentVersion}).")
                    is UpdateState.Failed -> Text(state.message)
                    is UpdateState.Available -> {
                        Text("MihonLift ${state.release.version} (you have ${Updates.currentVersion}). Download: ${formatBytes(state.release.apkSize)}.")
                        if (state.release.notes.isNotBlank()) {
                            Text(
                                state.release.notes,
                                style = MaterialTheme.typography.bodySmall,
                                color = muted,
                                modifier = Modifier.padding(top = 12.dp).heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                            )
                        }
                    }
                    is UpdateState.Downloading -> {
                        Text("Downloading MihonLift ${state.release.version}…")
                        LinearProgressIndicator(
                            progress = { if (state.total > 0) state.done.toFloat() / state.total else 0f },
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        )
                        Text("${formatBytes(state.done)} of ${formatBytes(state.total)}", style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 4.dp))
                    }
                    is UpdateState.ReadyToInstall -> {
                        Text("Downloaded and checked. Android will ask you to confirm the update; your library, settings and backups are kept.")
                        if (!canInstall) {
                            Text(
                                "First allow MihonLift to install apps (Android's \"Install unknown apps\" setting), then come back.",
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    }
                    is UpdateState.Installing -> Text("Waiting for Android's installer…")
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateState.Available -> TextButton(onClick = { Updates.download(context, state.release) }) { Text("Download and install") }
                is UpdateState.Downloading -> TextButton(onClick = { Updates.cancel() }) { Text("Cancel") }
                is UpdateState.ReadyToInstall -> if (canInstall) {
                    TextButton(onClick = { Updates.install(context, state.release, state.apk) }) { Text("Install") }
                } else {
                    TextButton(onClick = { context.startActivity(Updates.allowInstallIntent(context)) }) { Text("Allow") }
                }
                is UpdateState.Failed -> TextButton(onClick = { Updates.check() }) { Text("Try again") }
                else -> TextButton(onClick = onClose) { Text("Close") }
            }
        },
        dismissButton = {
            when (state) {
                is UpdateState.Available -> TextButton(onClick = { uri.openUri(state.release.pageUrl) }) { Text("Release page") }
                is UpdateState.Downloading, is UpdateState.Installing -> Unit
                is UpdateState.Failed, is UpdateState.ReadyToInstall -> TextButton(onClick = onClose) { Text("Later") }
                else -> Unit
            }
        },
    )
}
