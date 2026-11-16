package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.ServerProfile
import com.example.data.local.StartupBehavior
import com.example.data.local.ThemeMode
import com.example.data.local.UserSettings
import com.example.data.model.SortMethod
import com.example.data.model.SortOrder
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: UserSettings,
    savedServers: List<ServerProfile> = emptyList(),
    onThemeModeChange: (ThemeMode) -> Unit,
    onStartupBehaviorChange: (StartupBehavior) -> Unit = {},
    onStartupEndpointChange: (Long) -> Unit = {},
    onDefaultSortChange: (SortMethod, SortOrder) -> Unit,
    onDirsFirstChange: (Boolean) -> Unit,
    onWordWrapChange: (Boolean) -> Unit,
    onLineNumbersChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text("Settings") }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    ElevatedCard(
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Startup Behavior",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Choose what opens automatically when you launch MiniClient.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                StartupBehavior.entries.forEach { behavior ->
                                    FilterChip(
                                        selected = settings.startupBehavior == behavior,
                                        onClick = { onStartupBehaviorChange(behavior) },
                                        label = { Text(behavior.label) },
                                        modifier = Modifier.testTag("startup_behavior_${behavior.name.lowercase()}")
                                    )
                                }
                            }

                            if (settings.startupBehavior == StartupBehavior.SPECIFIC_ENDPOINT) {
                                HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
                                Text(
                                    text = "Pinned Startup Endpoint",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (savedServers.isEmpty()) {
                                    Text(
                                        text = "No saved endpoints yet. Connect to a miniserve instance on the Connect tab first to select it here.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        savedServers.forEach { profile ->
                                            val isSelected = settings.startupEndpointId == profile.id
                                            ListItem(
                                                headlineContent = {
                                                    Text(
                                                        text = profile.name,
                                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                },
                                                supportingContent = {
                                                    Text(
                                                        text = profile.baseUrl,
                                                        style = MaterialTheme.typography.bodySmall.copy(
                                                            fontFamily = JetBrainsMonoFontFamily
                                                        ),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                },
                                                leadingContent = {
                                                    RadioButton(
                                                        selected = isSelected,
                                                        onClick = null
                                                    )
                                                },
                                                colors = ListItemDefaults.colors(
                                                    containerColor = if (isSelected) {
                                                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
                                                    } else {
                                                        Color.Transparent
                                                    }
                                                ),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(MaterialTheme.shapes.medium)
                                                    .clickable { onStartupEndpointChange(profile.id) }
                                                    .testTag("startup_endpoint_${profile.id}")
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    ElevatedCard(
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Appearance",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Choose between miniserve Squirrel Light, Ayu Dark, or follow device theme.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ThemeMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = settings.themeMode == mode,
                                        onClick = { onThemeModeChange(mode) },
                                        label = { Text(mode.label) },
                                        modifier = Modifier.testTag("theme_chip_${mode.name.lowercase()}")
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    ElevatedCard(
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Directory Browsing",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Default Sort Column",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SortMethod.entries.forEach { method ->
                                    FilterChip(
                                        selected = settings.defaultSortMethod == method,
                                        onClick = { onDefaultSortChange(method, settings.defaultSortOrder) },
                                        label = { Text(method.label) },
                                        modifier = Modifier.testTag("sort_method_${method.name.lowercase()}")
                                    )
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SortOrder.entries.forEach { order ->
                                    FilterChip(
                                        selected = settings.defaultSortOrder == order,
                                        onClick = { onDefaultSortChange(settings.defaultSortMethod, order) },
                                        label = { Text(order.label) },
                                        modifier = Modifier.testTag("sort_order_${order.name.lowercase()}")
                                    )
                                }
                            }

                            HorizontalDivider()
                            ToggleSettingRow(
                                title = "Folders First",
                                subtitle = "Pin subdirectories above files in directory listings",
                                checked = settings.dirsFirst,
                                onCheckedChange = onDirsFirstChange,
                                tag = "setting_dirs_first_switch"
                            )
                        }
                    }
                }

                item {
                    ElevatedCard(
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "Viewer & Editor",
                                style = MaterialTheme.typography.titleMedium
                            )
                            ToggleSettingRow(
                                title = "Word Wrap by Default",
                                subtitle = "Wrap long code lines instead of scrolling horizontally",
                                checked = settings.wordWrapInViewer,
                                onCheckedChange = onWordWrapChange,
                                tag = "setting_word_wrap_switch"
                            )
                            HorizontalDivider()
                            ToggleSettingRow(
                                title = "Show Line Numbers",
                                subtitle = "Display line gutter in code viewer and text editor",
                                checked = settings.showLineNumbers,
                                onCheckedChange = onLineNumbersChange,
                                tag = "setting_line_numbers_switch"
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}
