package dev.desx.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.update.UpdateCheckStatus
import dev.desx.update.UpdateDownloadState
import dev.desx.update.UpdateInfo
import dev.desx.ui.components.*
import kotlin.math.roundToInt

@Composable
fun UpdatesScreen(
    appVersionLabel: String,
    checkStatus: UpdateCheckStatus,
    availableUpdate: UpdateInfo?,
    latestRelease: UpdateInfo?,
    downloadState: UpdateDownloadState,
    autoCheck: Boolean,
    autoInstall: Boolean,
    updateNotifications: Boolean,
    lastCheckedAt: Long,
    onCheckForUpdates: () -> Unit,
    onInstallUpdate: () -> Unit,
    onSetAutoCheck: (Boolean) -> Unit,
    onSetAutoInstall: (Boolean) -> Unit,
    onSetUpdateNotifications: (Boolean) -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenReleasePage: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var changelogExpanded by remember { mutableStateOf(false) }
    val isChecking = checkStatus is UpdateCheckStatus.Checking
    val installedSummary = buildString {
        append("Installed: ")
        append(appVersionLabel)
        if (lastCheckedAt > 0L) {
            append(" · Checked ")
            append(
                DateUtils.getRelativeTimeSpanString(
                    lastCheckedAt,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS
                )
            )
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .offset(x = (-12).dp)
                    .size(48.dp)
                    .semantics { contentDescription = "Back to settings" }
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(24.dp)
                )
            }

            Text(
                text = "Updates",
                fontSize = 36.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            UpdateStatusCard(
                appVersionLabel = appVersionLabel,
                checkStatus = checkStatus,
                availableUpdate = availableUpdate,
                downloadState = downloadState,
                installedSummary = installedSummary,
                onInstallUpdate = onInstallUpdate,
                onOpenReleasePage = onOpenReleasePage
            )
        }

        Column {
            SettingsSectionHeader("General")
            SettingsCard {
                SettingsToggleRow(
                    label = "Automatically check for updates",
                    checked = autoCheck,
                    onCheckedChange = onSetAutoCheck
                )
                SettingsToggleRow(
                    label = "Install updates automatically",
                    subtitle = "Downloads and opens the installer when an update is found · needs permission to install apps",
                    checked = autoInstall,
                    onCheckedChange = onSetAutoInstall
                )
                SettingsToggleRow(
                    label = "Update notifications",
                    checked = updateNotifications,
                    onCheckedChange = onSetUpdateNotifications
                )
                SettingsActionRow(
                    label = "Android notification settings",
                    subtitle = "Choose which notifications Android allows",
                    buttonLabel = "Open",
                    onClick = onOpenNotificationSettings,
                    showDivider = false
                )
            }
        }

        Column {
            SettingsSectionHeader("Share app")
            SettingsCard {
                SettingsActionRow(
                    label = "Share app APK",
                    subtitle = "Share the installed package as a file",
                    buttonLabel = "Share",
                    onClick = {},
                    showDivider = false
                )
            }
        }

        Column {
            SettingsSectionHeader("Changelogs")
            SettingsCard {
                val release = latestRelease
                SettingsNavRow(
                    label = release?.let { "v${it.versionName}" } ?: appVersionLabel,
                    subtitle = when {
                        release == null -> "Check for updates to load release notes"
                        changelogExpanded -> release.notes.ifBlank { "No release notes for this version" }
                        else -> "Tap for details"
                    },
                    onClick = {
                        if (release != null) {
                            changelogExpanded = !changelogExpanded
                        }
                    },
                    showDivider = false
                )
            }
        }

        Button(
            onClick = onCheckForUpdates,
            enabled = !isChecking,
            shape = RoundedCornerShape(26.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Text(
                text = if (isChecking) "Checking…" else "Check for updates",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun UpdateStatusCard(
    appVersionLabel: String,
    checkStatus: UpdateCheckStatus,
    availableUpdate: UpdateInfo?,
    downloadState: UpdateDownloadState,
    installedSummary: String,
    onInstallUpdate: () -> Unit,
    onOpenReleasePage: (String) -> Unit
) {
    val available = (checkStatus as? UpdateCheckStatus.UpdateAvailable)?.info ?: availableUpdate
    val title: String
    val subtitle: String
    when (checkStatus) {
        UpdateCheckStatus.Idle -> {
            title = "App update"
            subtitle = "Release notes and installation options · Installed: $appVersionLabel"
        }
        UpdateCheckStatus.Checking -> {
            title = "Checking for updates"
            subtitle = "Looking for the latest GitHub release · $installedSummary"
        }
        UpdateCheckStatus.UpToDate -> {
            title = "You're up to date"
            subtitle = installedSummary
        }
        is UpdateCheckStatus.UpdateAvailable -> {
            title = "Update available · v${checkStatus.info.versionName}"
            subtitle = installedSummary
        }
        UpdateCheckStatus.NoReleases -> {
            title = "No releases published yet"
            subtitle = installedSummary
        }
        is UpdateCheckStatus.Error -> {
            title = "Couldn't check for updates"
            subtitle = "${checkStatus.message} · $installedSummary"
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                when (checkStatus) {
                    UpdateCheckStatus.Checking -> CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(32.dp)
                    )
                    is UpdateCheckStatus.UpdateAvailable -> Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp)
                    )
                    is UpdateCheckStatus.Error -> Icon(
                        imageVector = Icons.Outlined.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(32.dp)
                    )
                    else -> Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 16.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (checkStatus is UpdateCheckStatus.UpdateAvailable && available != null) {
                if (available.notes.isNotBlank()) {
                    Text(
                        text = available.notes,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (downloadState is UpdateDownloadState.Ready) 2 else 4
                    )
                }
                when (downloadState) {
                    UpdateDownloadState.Idle -> {
                        UpdateActionRow(
                            info = available,
                            primaryLabel = "Install update",
                            primaryEnabled = available.apkUrl.isNotBlank(),
                            onPrimary = onInstallUpdate,
                            onOpenReleasePage = onOpenReleasePage
                        )
                    }
                    is UpdateDownloadState.Downloading -> {
                        if (downloadState.progress != null) {
                            LinearProgressIndicator(
                                progress = { downloadState.progress.coerceIn(0f, 1f) },
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "Downloading… ${(downloadState.progress * 100).roundToInt()}%",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LinearProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "Downloading update…",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    UpdateDownloadState.Verifying -> {
                        LinearProgressIndicator(
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Verifying download…",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    is UpdateDownloadState.Ready -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = onInstallUpdate,
                                shape = RoundedCornerShape(22.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                                modifier = Modifier.height(44.dp)
                            ) {
                                Text(text = "Install", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            }
                            if (available.htmlUrl.isNotBlank()) {
                                TextButton(onClick = { onOpenReleasePage(available.htmlUrl) }) {
                                    Text(text = "View release", fontSize = 14.sp)
                                }
                            }
                        }
                    }
                    is UpdateDownloadState.Error -> {
                        Text(
                            text = downloadState.message,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.error
                        )
                        UpdateActionRow(
                            info = available,
                            primaryLabel = "Retry",
                            primaryEnabled = available.apkUrl.isNotBlank(),
                            onPrimary = onInstallUpdate,
                            onOpenReleasePage = onOpenReleasePage
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateActionRow(
    info: UpdateInfo,
    primaryLabel: String,
    primaryEnabled: Boolean,
    onPrimary: () -> Unit,
    onOpenReleasePage: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Button(
            onClick = onPrimary,
            enabled = primaryEnabled,
            shape = RoundedCornerShape(22.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
            modifier = Modifier.height(44.dp)
        ) {
            Text(text = primaryLabel, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        if (info.htmlUrl.isNotBlank()) {
            TextButton(onClick = { onOpenReleasePage(info.htmlUrl) }) {
                Text(text = "View release", fontSize = 14.sp)
            }
        }
    }
}
