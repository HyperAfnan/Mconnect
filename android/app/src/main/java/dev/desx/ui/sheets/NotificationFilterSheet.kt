package dev.desx.ui.sheets

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.desx.notifications.DeckNotificationListenerService
import dev.desx.notifications.NotificationFilterManager
import dev.desx.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class InstalledAppItem(
    val packageName: String,
    val appName: String,
    val icon: Drawable?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationFilterSheet(
    filterManager: NotificationFilterManager,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val masterEnabled by filterManager.masterEnabled.collectAsStateWithLifecycle()
    val ignoreOngoing by filterManager.ignoreOngoing.collectAsStateWithLifecycle()
    val privacyMode by filterManager.privacyMode.collectAsStateWithLifecycle()
    val blockedPackages by filterManager.blockedPackages.collectAsStateWithLifecycle()

    var searchQuery by remember { mutableStateOf("") }
    var installedApps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var isLoadingApps by remember { mutableStateOf(true) }

    var isPermissionGranted by remember {
        mutableStateOf(DeckNotificationListenerService.isNotificationAccessGranted(context))
    }

    // Refresh permission status when sheet is active
    LaunchedEffect(Unit) {
        isPermissionGranted = DeckNotificationListenerService.isNotificationAccessGranted(context)
    }

    // Load installed applications asynchronously on IO thread
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            try {
                val pm = context.packageManager
                val intent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val launcherPackages = pm.queryIntentActivities(intent, 0)
                    .mapNotNull { it.activityInfo?.packageName }
                    .toSet()

                val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                    .filter { appInfo ->
                        val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                        val isUpdatedSystem = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                        appInfo.packageName != "dev.desx" && (launcherPackages.contains(appInfo.packageName) || !isSystem || isUpdatedSystem)
                    }
                    .map { appInfo ->
                        val name = pm.getApplicationLabel(appInfo).toString()
                        val icon = try { pm.getApplicationIcon(appInfo) } catch (_: Exception) { null }
                        InstalledAppItem(appInfo.packageName, name, icon)
                    }
                    .distinctBy { it.packageName }
                    .sortedBy { it.appName.lowercase() }

                withContext(Dispatchers.Main) {
                    installedApps = apps
                    isLoadingApps = false
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    isLoadingApps = false
                }
            }
        }
    }

    val filteredApps = remember(installedApps, searchQuery) {
        if (searchQuery.isBlank()) {
            installedApps
        } else {
            val q = searchQuery.trim().lowercase()
            installedApps.filter {
                it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DeckDarkBg,
        dragHandle = { BottomSheetDefaults.DragHandle(color = DeckTextSecondary) }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.9f)
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column {
                    Text(
                        text = "Notification Sync",
                        style = MaterialTheme.typography.titleLarge.copy(
                            color = DeckTextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Text(
                        text = "Forward and filter alerts to Arch Linux",
                        style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary)
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = DeckTextSecondary)
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Permission Warning Card
            if (!isPermissionGranted) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = DeckWarning.copy(alpha = 0.15f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, DeckWarning.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            contentDescription = "Permission Warning",
                            tint = DeckWarning,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Notification Access Required",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    color = DeckWarning
                                )
                            )
                            Text(
                                text = "Allow MConnect to access notifications in Android Settings.",
                                style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = {
                                try {
                                    val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                    context.startActivity(intent)
                                } catch (_: Exception) {}
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = DeckWarning),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Grant", color = DeckDarkBg, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Global Toggles Card
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = DeckSurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    // Master Sync Toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Master Notification Sync",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = DeckTextPrimary
                                )
                            )
                            Text(
                                text = if (masterEnabled) "Syncing notifications to desktop" else "All sync paused",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = if (masterEnabled) DeckSuccess else DeckTextSecondary
                                )
                            )
                        }
                        Switch(
                            checked = masterEnabled,
                            onCheckedChange = { filterManager.setMasterEnabled(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = DeckTextPrimary,
                                checkedTrackColor = DeckAccent
                            )
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = DeckSurfaceVariant)

                    // Ignore Ongoing Toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Ignore Ongoing & Background Alerts",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = DeckTextPrimary
                                )
                            )
                            Text(
                                text = "Filters media controls, pedometers, and download progress",
                                style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary)
                            )
                        }
                        Switch(
                            checked = ignoreOngoing,
                            onCheckedChange = { filterManager.setIgnoreOngoing(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = DeckTextPrimary,
                                checkedTrackColor = DeckAccent
                            )
                        )
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp), color = DeckSurfaceVariant)

                    // Privacy Mode Toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Privacy Mode (Mask Message Body)",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    color = DeckTextPrimary
                                )
                            )
                            Text(
                                text = "Hides text preview on desktop for privacy",
                                style = MaterialTheme.typography.bodySmall.copy(color = DeckTextSecondary)
                            )
                        }
                        Switch(
                            checked = privacyMode,
                            onCheckedChange = { filterManager.setPrivacyMode(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = DeckTextPrimary,
                                checkedTrackColor = DeckAccent
                            )
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // App Filter Section Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "App Filtering (${installedApps.size - blockedPackages.size} / ${installedApps.size} allowed)",
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = DeckTextPrimary,
                        fontWeight = FontWeight.Bold
                    ),
                    modifier = Modifier.weight(1f)
                )

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = { filterManager.allowAll() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("Allow All", color = DeckAccent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(
                        onClick = { filterManager.blockAll(installedApps.map { it.packageName }) },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("Block All", color = DeckDanger, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Search Bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search installed applications...", color = DeckTextSecondary) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = DeckTextSecondary) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear", tint = DeckTextSecondary)
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = DeckAccent,
                    unfocusedBorderColor = DeckSurfaceVariant,
                    focusedContainerColor = DeckSurface,
                    unfocusedContainerColor = DeckSurface,
                    focusedTextColor = DeckTextPrimary,
                    unfocusedTextColor = DeckTextPrimary
                )
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Applications List
            if (isLoadingApps) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = DeckAccent)
                }
            } else if (filteredApps.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text("No matching applications found", color = DeckTextSecondary)
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredApps, key = { it.packageName }) { app ->
                        val isAllowed = !blockedPackages.contains(app.packageName)
                        AppFilterRow(
                            app = app,
                            isAllowed = isAllowed,
                            onToggle = { filterManager.togglePackage(app.packageName) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AppFilterRow(
    app: InstalledAppItem,
    isAllowed: Boolean,
    onToggle: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isAllowed) DeckSurface else DeckSurface.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // App Icon
            val imageBitmap = remember(app.icon) {
                try {
                    app.icon?.toBitmap(width = 96, height = 96)?.asImageBitmap()
                } catch (_: Exception) {
                    null
                }
            }

            if (imageBitmap != null) {
                Image(
                    bitmap = imageBitmap,
                    contentDescription = app.appName,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(DeckSurfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Notifications,
                        contentDescription = null,
                        tint = DeckTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.appName,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = if (isAllowed) DeckTextPrimary else DeckTextSecondary
                    ),
                    maxLines = 1
                )
                Text(
                    text = app.packageName,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 11.sp,
                        color = DeckTextSecondary
                    ),
                    maxLines = 1
                )
            }

            Switch(
                checked = isAllowed,
                onCheckedChange = { onToggle() },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = DeckTextPrimary,
                    checkedTrackColor = DeckSuccess,
                    uncheckedThumbColor = DeckTextSecondary,
                    uncheckedTrackColor = DeckSurfaceVariant
                )
            )
        }
    }
}
