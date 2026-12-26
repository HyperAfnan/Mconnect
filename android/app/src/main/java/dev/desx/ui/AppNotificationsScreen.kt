package dev.desx.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.desx.ui.components.MConnectTopBar
import dev.desx.ui.components.SettingsCard
import dev.desx.ui.components.SettingsSearchField
import dev.desx.ui.components.SettingsToggleRow
import dev.desx.ui.components.TopBarTrailingAction
import dev.desx.ui.notifications.NotificationAppEntry

@Composable
fun AppNotificationsScreen(
    installedApps: List<NotificationAppEntry>,
    isLoadingApps: Boolean,
    blockedNotificationPackages: Set<String>,
    onToggleNotificationPackage: (String) -> Unit,
    onOpenMenu: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var appSearchQuery by remember { mutableStateOf("") }

    val filteredApps = remember(installedApps, appSearchQuery) {
        val q = appSearchQuery.trim().lowercase()
        if (q.isEmpty()) installedApps
        else installedApps.filter {
            it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            MConnectTopBar(
                title = "App notifications",
                onOpenMenu = onOpenMenu,
                trailingAction = TopBarTrailingAction.Back(onClick = onBack)
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "app_list_card") {
                SettingsCard {
                    SettingsSearchField(
                        query = appSearchQuery,
                        onQueryChange = { appSearchQuery = it },
                        showDivider = !isLoadingApps && filteredApps.isNotEmpty()
                    )
                    if (isLoadingApps) {
                        Text(
                            text = "Loading apps…",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp)
                        )
                    } else if (filteredApps.isEmpty()) {
                        Text(
                            text = "No apps match your search",
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp)
                        )
                    } else {
                        filteredApps.forEachIndexed { index, app ->
                            val allowed = app.packageName !in blockedNotificationPackages
                            val kind = if (app.isSystem) "System" else "Installed"
                            val status = if (allowed) "Forwarded" else "Muted"
                            SettingsToggleRow(
                                label = app.appName,
                                subtitle = "$kind · $status",
                                checked = allowed,
                                onCheckedChange = { onToggleNotificationPackage(app.packageName) },
                                showDivider = index != filteredApps.lastIndex
                            )
                        }
                    }
                }
            }
        }
    }
}
