package dev.desx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.ui.components.*

/**
 * Placeholder Updates screen matching the v2 prototype layout (local UI state only).
 */
@Composable
fun UpdatesScreen(
    appVersionLabel: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var autoCheck by remember { mutableStateOf(true) }
    var autoInstall by remember { mutableStateOf(false) }
    var updateNotifications by remember { mutableStateOf(true) }
    var changelogExpanded by remember { mutableStateOf(false) }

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

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(32.dp)
                    )
                    Column {
                        Text(
                            text = "App update",
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Release notes and installation options · Installed: $appVersionLabel",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        Column {
            SettingsSectionHeader("General")
            SettingsCard {
                SettingsToggleRow(
                    label = "Automatically check for updates",
                    checked = autoCheck,
                    onCheckedChange = { autoCheck = it }
                )
                SettingsToggleRow(
                    label = "Install updates automatically",
                    subtitle = "Needs Android 12+ and permission to install apps",
                    checked = autoInstall,
                    onCheckedChange = { autoInstall = it }
                )
                SettingsToggleRow(
                    label = "Update notifications",
                    checked = updateNotifications,
                    onCheckedChange = { updateNotifications = it }
                )
                SettingsActionRow(
                    label = "Android notification settings",
                    subtitle = "Choose which notifications Android allows",
                    buttonLabel = "Open",
                    onClick = {},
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
                SettingsNavRow(
                    label = appVersionLabel,
                    subtitle = if (changelogExpanded) {
                        "Macro deck, phone mic, virtual webcam, screen share, clipboard and notification sync, QR pairing"
                    } else {
                        "Tap for details"
                    },
                    onClick = { changelogExpanded = !changelogExpanded },
                    showDivider = false
                )
            }
        }

        Button(
            onClick = {},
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
                text = "Check for updates",
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
