package com.owlynights.mihonlift.ui.update

import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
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
    // Commit builds (CI artifacts) don't check for updates: just say which commit this is.
    if (com.owlynights.mihonlift.BuildConfig.COMMIT_BUILD) {
        TextPreference(
            stringResource(R.string.setting_updates),
            subtitle = stringResource(R.string.update_commit_build, Updates.currentVersion),
            icon = Icons.Outlined.SystemUpdate,
        )
        return
    }
    val state by Updates.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    val subtitle = when (val s = state) {
        is UpdateState.Available -> stringResource(R.string.update_version_available, s.release.version)
        is UpdateState.Downloading -> stringResource(R.string.update_downloading_short, s.release.version)
        is UpdateState.ReadyToInstall -> stringResource(R.string.update_ready_short, s.release.version)
        else -> stringResource(R.string.update_current_version, Updates.currentVersion)
    }
    TextPreference(stringResource(R.string.setting_updates), subtitle = subtitle, icon = Icons.Outlined.SystemUpdate, onClick = {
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
                    is UpdateState.Available, is UpdateState.Downloading, is UpdateState.ReadyToInstall, is UpdateState.Installing ->
                        stringResource(R.string.update_title_available)
                    is UpdateState.UpToDate -> stringResource(R.string.update_title_up_to_date)
                    is UpdateState.Failed -> stringResource(R.string.update_title_failed)
                    else -> stringResource(R.string.update_title_checking)
                },
            )
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                when (state) {
                    UpdateState.Idle, UpdateState.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    UpdateState.UpToDate -> Text(stringResource(R.string.update_latest, Updates.currentVersion))
                    is UpdateState.Failed -> Text(stringResource(state.reason, state.detail))
                    is UpdateState.Available -> {
                        Text(stringResource(R.string.update_available_text, state.release.version, Updates.currentVersion, formatBytes(state.release.apkSize)))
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
                        Text(stringResource(R.string.update_downloading, state.release.version))
                        LinearProgressIndicator(
                            progress = { if (state.total > 0) state.done.toFloat() / state.total else 0f },
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        )
                        Text(stringResource(R.string.update_progress, formatBytes(state.done), formatBytes(state.total)), style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 4.dp))
                    }
                    is UpdateState.ReadyToInstall -> {
                        Text(stringResource(R.string.update_ready_text))
                        if (!canInstall) {
                            Text(
                                stringResource(R.string.update_allow_install),
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 12.dp),
                            )
                        }
                    }
                    is UpdateState.Installing -> Text(stringResource(R.string.update_installing))
                }
            }
        },
        confirmButton = {
            when (state) {
                is UpdateState.Available -> TextButton(onClick = { Updates.download(context, state.release) }) { Text(stringResource(R.string.update_download_install)) }
                is UpdateState.Downloading -> TextButton(onClick = { Updates.cancel() }) { Text(stringResource(R.string.action_cancel)) }
                is UpdateState.ReadyToInstall -> if (canInstall) {
                    TextButton(onClick = { Updates.install(context, state.release, state.apk) }) { Text(stringResource(R.string.update_install)) }
                } else {
                    TextButton(onClick = { context.startActivity(Updates.allowInstallIntent(context)) }) { Text(stringResource(R.string.action_allow)) }
                }
                is UpdateState.Failed -> TextButton(onClick = { Updates.check() }) { Text(stringResource(R.string.action_try_again)) }
                else -> TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) }
            }
        },
        dismissButton = {
            when (state) {
                is UpdateState.Available -> TextButton(onClick = { uri.openUri(state.release.pageUrl) }) { Text(stringResource(R.string.update_release_page)) }
                is UpdateState.Downloading, is UpdateState.Installing -> Unit
                is UpdateState.Failed, is UpdateState.ReadyToInstall -> TextButton(onClick = onClose) { Text(stringResource(R.string.action_later)) }
                else -> Unit
            }
        },
    )
}
