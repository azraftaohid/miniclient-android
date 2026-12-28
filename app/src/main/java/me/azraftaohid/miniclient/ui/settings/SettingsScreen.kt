package me.azraftaohid.miniclient.ui.settings

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.core.SortDirection
import me.azraftaohid.miniclient.core.SortField
import me.azraftaohid.miniclient.core.Sorting
import me.azraftaohid.miniclient.files.RemoteEntry
import me.azraftaohid.miniclient.servers.ServerProfile
import me.azraftaohid.miniclient.storage.BrowseDensity
import me.azraftaohid.miniclient.storage.StartupBehavior
import me.azraftaohid.miniclient.storage.ThemeMode
import me.azraftaohid.miniclient.ui.browse.EntryRowPreview
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.TabScreen
import me.azraftaohid.miniclient.ui.common.groupPositionOf
import me.azraftaohid.miniclient.ui.common.label
import me.azraftaohid.miniclient.ui.common.labelFor
import me.azraftaohid.miniclient.ui.theme.MonoFontFamily

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onOpenCertificates: () -> Unit,
    onOpenLicenses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val problem by viewModel.problem.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(problem) {
        val message = problem?.message ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        viewModel.onProblemShown()
    }
    TabScreen("Settings", modifier) { padding ->
        state?.let { SettingsList(it, viewModel, onOpenCertificates, onOpenLicenses, Modifier.padding(padding)) }
    }
}

@Composable
private fun SettingsList(
    state: SettingsState,
    viewModel: SettingsViewModel,
    onOpenCertificates: () -> Unit,
    onOpenLicenses: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings = state.settings
    val dividerColor = MaterialTheme.colorScheme.outlineVariant
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("settings_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Section("Startup", "What opens when you start MiniClient.") {
                    Choices(
                        StartupBehavior.entries, settings.startup, { it.label }, "startup", viewModel::setStartup,
                    )
                    if (settings.startup == StartupBehavior.SPECIFIC_SERVER) {
                        HorizontalDivider(color = dividerColor)
                        StartupServers(state.servers, settings.startupServerId, viewModel::setStartupServer)
                    }
                }
            }
            item {
                Section("Appearance") {
                    Choices(ThemeMode.entries, settings.theme, { it.label }, "theme", viewModel::setTheme)
                }
            }
            item {
                Section("Folders") {
                    Text(
                        "Sort by",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SortChoices(settings.sorting, viewModel::setSorting)
                    HorizontalDivider(color = dividerColor)
                    SwitchRow(
                        title = "Folders first",
                        text = "Show folders above files",
                        isOn = settings.sorting.foldersFirst,
                        onChange = { isOn -> viewModel.setSorting { it.copy(foldersFirst = isOn) } },
                        tag = "folders_first",
                    )
                    HorizontalDivider(color = dividerColor)
                    SwitchRow(
                        title = "Hide dotfiles",
                        text = "Hide files and folders starting with a dot when the server lists them",
                        isOn = settings.hideDotfiles,
                        onChange = viewModel::setHideDotfiles,
                        tag = "hide_dotfiles",
                    )
                    HorizontalDivider(color = dividerColor)
                    Text(
                        "Item density",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Choices(
                        BrowseDensity.entries,
                        settings.browseDensity,
                        { it.label },
                        "density",
                        viewModel::setBrowseDensity,
                    )
                    DensityPreview(settings.browseDensity)
                }
            }
            item {
                Section("Viewer and editor") {
                    SwitchRow(
                        title = "Word wrap",
                        text = "Wrap long lines instead of scrolling sideways",
                        isOn = settings.wordWrap,
                        onChange = viewModel::setWordWrap,
                        tag = "word_wrap",
                    )
                    HorizontalDivider(color = dividerColor)
                    SwitchRow(
                        title = "Line numbers",
                        text = "Show the number of each line next to the text",
                        isOn = settings.lineNumbers,
                        onChange = viewModel::setLineNumbers,
                        tag = "line_numbers",
                    )
                }
            }
            item {
                Section("Security") {
                    SwitchRow(
                        title = "Trust Android user CAs",
                        text = "Trust CAs installed in Android Settings for saved servers",
                        isOn = settings.trustUserCertificates,
                        onChange = viewModel::setTrustUserCertificates,
                        tag = "trust_user_certs",
                    )
                    HorizontalDivider(color = dividerColor)
                    val certificatesSubtitle = when (state.trustedCertificateCount) {
                        0 -> "Import custom CA certificates for private servers"
                        1 -> "1 custom CA certificate imported"
                        else -> "${state.trustedCertificateCount} custom CA certificates imported"
                    }
                    LinkRow(
                        title = "Trusted certificates",
                        onClick = onOpenCertificates,
                        tag = "open_certificates",
                        text = certificatesSubtitle,
                    )
                }
            }
            item { Section("About") { LinkRow("Open source licenses", onOpenLicenses, "open_licenses") } }
        }
    }
}

@Composable
private fun SortChoices(sorting: Sorting, onChange: ((Sorting) -> Sorting) -> Unit) {
    Choices(SortField.entries, sorting.field, { it.label }, "sort") { field -> onChange { it.copy(field = field) } }
    Choices(SortDirection.entries, sorting.direction, { it.labelFor(sorting.field) }, "order") { direction ->
        onChange { it.copy(direction = direction) }
    }
}

@Composable
private fun StartupServers(servers: List<ServerProfile>, selectedId: String?, onSelect: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    if (servers.isEmpty()) {
        Text(
            "There are no saved servers yet. Add one in the Servers tab first.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
    servers.forEach { server ->
        val isSelected = server.id == selectedId
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .selectable(isSelected, role = Role.RadioButton) { onSelect(server.id) }
                .padding(horizontal = 4.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = isSelected,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                    selectedColor = colors.primary,
                    unselectedColor = colors.onSurfaceVariant,
                ),
            )
            Column {
                Text(
                    server.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    server.address.url,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                    color = colors.onSurfaceVariant,
                    // With large text, one line has no room for the port.
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun Section(title: String, text: String? = null, content: @Composable ColumnScope.() -> Unit) {
    ExpressiveCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (text != null) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            content()
        }
    }
}

/** One chip per option. Each has the test tag `<tag>_<option>`. */
@Composable
private fun <T : Enum<T>> Choices(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    tag: String,
    onSelect: (T) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            val isSelected = option == selected
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(option) },
                label = { Text(label(option)) },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = colors.primaryContainer,
                    selectedLabelColor = colors.onPrimaryContainer,
                    containerColor = colors.background,
                    labelColor = colors.onSurfaceVariant,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = colors.outline,
                    selectedBorderColor = colors.primary,
                    borderWidth = 1.dp,
                    selectedBorderWidth = 1.dp,
                ),
                modifier = Modifier.testTag("${tag}_${option.name.lowercase()}"),
            )
        }
    }
}

@Composable
private fun SwitchRow(title: String, text: String, isOn: Boolean, onChange: (Boolean) -> Unit, tag: String) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(isOn, role = Role.Switch, onValueChange = onChange)
            .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                text,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
        Switch(
            checked = isOn,
            onCheckedChange = null,
            thumbContent = if (isOn) {
                {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        modifier = Modifier.size(SwitchDefaults.IconSize),
                    )
                }
            } else {
                null
            },
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onPrimary,
                checkedTrackColor = colors.primary,
                checkedIconColor = colors.primary,
                uncheckedThumbColor = colors.onSurfaceVariant,
                uncheckedTrackColor = colors.surfaceContainerHigh,
                uncheckedBorderColor = colors.outline,
            ),
        )
    }
}

/** Opens another page. */
@Composable
private fun LinkRow(title: String, onClick: () -> Unit, tag: String, text: String? = null) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            if (text != null) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.onSurfaceVariant,
        )
    }
}

private val StartupBehavior.label: String
    get() = when (this) {
        StartupBehavior.LAST_OPENED -> "Last opened server"
        StartupBehavior.SPECIFIC_SERVER -> "Specific server"
        StartupBehavior.SERVERS_TAB -> "Server list"
    }

private val ThemeMode.label: String
    get() = when (this) {
        ThemeMode.SYSTEM -> "Same as device"
        ThemeMode.LIGHT -> "Squirrel Light"
        ThemeMode.DARK -> "Ayu Dark"
    }

private val previewEntries = listOf(
    RemoteEntry(
        name = "docs",
        isFolder = true,
        size = null,
        modified = "3 days ago",
        isSymlink = false,
        symlinkTarget = null,
        canDelete = false,
        link = "",
    ),
    RemoteEntry(
        name = "image.png",
        isFolder = false,
        size = "65.4 KiB",
        modified = "3 days ago",
        isSymlink = false,
        symlinkTarget = null,
        canDelete = false,
        link = "",
    ),
)

@Composable
private fun DensityPreview(density: BrowseDensity) {
    val colors = MaterialTheme.colorScheme
    val containerRadius = if (density == BrowseDensity.COMPACT) 24.dp else 28.dp
    ExpressiveCard(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        shape = RoundedCornerShape(containerRadius),
        containerColor = colors.background,
        borderColor = colors.outlineVariant,
    ) {
        Column(Modifier.padding(8.dp)) {
            previewEntries.forEachIndexed { index, entry ->
                EntryRowPreview(
                    entry = entry,
                    position = groupPositionOf(index, previewEntries.size),
                    density = density,
                    size = entry.size,
                )
            }
        }
    }
}
