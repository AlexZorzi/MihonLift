package com.owlynights.mihonlift.ui.components

import com.owlynights.mihonlift.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.ArrowCircleUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.owlynights.mihonlift.data.ChapterEntity
import com.owlynights.mihonlift.data.ChapterStatus
import kotlin.math.roundToInt

// ---------------------------------------------------------------- preferences (Mihon-style)

@Composable
fun PreferenceHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
fun TextPreference(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .let { if (onClick != null && enabled) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(end = 16.dp).size(24.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Normal),
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(16.dp))
            trailing()
        }
    }
}

@Composable
fun SwitchPreference(title: String, subtitle: String? = null, checked: Boolean, icon: ImageVector? = null, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    TextPreference(title, subtitle, icon, enabled, onClick = { onChange(!checked) }) {
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
fun <T> ListPreference(
    title: String,
    value: T,
    entries: List<Pair<T, String>>,
    icon: ImageVector? = null,
    subtitle: String? = null,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    TextPreference(title, subtitle ?: entries.firstOrNull { it.first == value }?.second ?: value.toString(), icon, onClick = { open = true })
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column {
                    entries.forEach { (v, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelect(v)
                                    open = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = v == value, onClick = {
                                onSelect(v)
                                open = false
                            })
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
fun SliderPreference(
    title: String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    icon: ImageVector? = null,
    format: (Int) -> String = { it.toString() },
    onChange: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    TextPreference(title, format(value), icon, onClick = { open = true })
    if (open) {
        var v by remember { mutableFloatStateOf(value.toFloat()) }
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column {
                    Text(format(snap(v, range, step)), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 8.dp))
                    Slider(
                        value = v,
                        onValueChange = { v = it },
                        valueRange = range.first.toFloat()..range.last.toFloat(),
                        steps = ((range.last - range.first) / step - 1).coerceAtLeast(0),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onChange(snap(v, range, step))
                    open = false
                }) { Text(stringResource(R.string.action_ok)) }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

private fun snap(v: Float, range: IntRange, step: Int): Int =
    (range.first + ((v - range.first) / step).roundToInt() * step).coerceIn(range.first, range.last)

// ---------------------------------------------------------------- empty / badges / status

@Composable
fun EmptyScreen(icon: ImageVector, message: String, modifier: Modifier = Modifier, action: @Composable (() -> Unit)? = null) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
        Spacer(Modifier.height(16.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}

/** Mihon-style count badge (top-left of library covers). */
@Composable
fun Badge(text: String, color: Color, textColor: Color, shape: RoundedCornerShape = RoundedCornerShape(4.dp)) {
    Text(
        text = text,
        color = textColor,
        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
        modifier = Modifier
            .background(color, shape)
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

@Composable
fun BadgeGroup(content: @Composable () -> Unit) {
    Row(Modifier.padding(4.dp)) {
        Box(Modifier) { Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) { content() } }
    }
}

enum class DisplayStatus { NEW, QUEUED, RUNNING, DONE, SKIPPED, FAILED, GONE, RESTORED, EXCLUDED }

/**
 * An upscaled chapter stays upscaled when settings or a manga's model change later: new settings
 * apply to chapters upscaled from then on ("Upscale again" redoes one on purpose).
 */
fun ChapterEntity.displayStatus(): DisplayStatus = when (status) {
    ChapterStatus.NEW -> DisplayStatus.NEW
    ChapterStatus.PENDING -> DisplayStatus.QUEUED
    ChapterStatus.RUNNING -> DisplayStatus.RUNNING
    ChapterStatus.DONE -> DisplayStatus.DONE
    ChapterStatus.SKIPPED -> DisplayStatus.SKIPPED
    ChapterStatus.FAILED -> DisplayStatus.FAILED
    ChapterStatus.GONE -> DisplayStatus.GONE
    ChapterStatus.RESTORED -> DisplayStatus.RESTORED
    ChapterStatus.EXCLUDED -> DisplayStatus.EXCLUDED
}

@Composable
fun DisplayStatus.label(): String = stringResource(
    when (this) {
        DisplayStatus.NEW -> R.string.status_not_upscaled
        DisplayStatus.QUEUED -> R.string.status_queued
        DisplayStatus.RUNNING -> R.string.status_upscaling
        DisplayStatus.DONE -> R.string.status_upscaled
        DisplayStatus.SKIPPED -> R.string.status_skipped
        DisplayStatus.FAILED -> R.string.status_failed
        DisplayStatus.GONE -> R.string.status_deleted
        DisplayStatus.RESTORED -> R.string.status_restored
        DisplayStatus.EXCLUDED -> R.string.status_excluded
    },
)

@Composable
fun ChapterStatusIcon(status: DisplayStatus, progress: Float?, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Box(modifier.size(24.dp), contentAlignment = Alignment.Center) {
        when (status) {
            DisplayStatus.NEW -> Icon(Icons.Outlined.ArrowCircleUp, stringResource(R.string.status_not_upscaled), tint = cs.onSurfaceVariant)
            DisplayStatus.EXCLUDED -> Icon(Icons.Outlined.ArrowCircleUp, stringResource(R.string.status_excluded), tint = cs.onSurfaceVariant.copy(alpha = 0.5f))
            DisplayStatus.QUEUED -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = cs.onSurfaceVariant)
            DisplayStatus.RUNNING -> if (progress != null) {
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(20.dp), strokeWidth = 2.dp, trackColor = cs.surfaceVariant)
            } else {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            DisplayStatus.DONE -> Icon(Icons.Filled.CheckCircle, stringResource(R.string.status_upscaled), tint = cs.tertiary)
            DisplayStatus.SKIPPED -> Icon(Icons.Outlined.RemoveCircleOutline, stringResource(R.string.status_skipped), tint = cs.onSurfaceVariant)
            DisplayStatus.FAILED -> Icon(Icons.Outlined.ErrorOutline, stringResource(R.string.status_failed), tint = cs.error)
            DisplayStatus.GONE -> Icon(Icons.Outlined.Block, stringResource(R.string.status_deleted), tint = cs.onSurfaceVariant)
            DisplayStatus.RESTORED -> Icon(Icons.Outlined.History, stringResource(R.string.status_restored), tint = cs.onSurfaceVariant)
        }
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    else -> "%.2f GB".format(bytes / 1024.0 / 1024.0 / 1024.0)
}

/**
 * Returns an action that asks for the notification permission (Android 13+) unless it is already
 * granted. Used when the user turns on background work, which reports progress in a notification.
 */
@androidx.compose.runtime.Composable
fun rememberNotificationPermissionRequest(): () -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }
    return {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            launcher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
