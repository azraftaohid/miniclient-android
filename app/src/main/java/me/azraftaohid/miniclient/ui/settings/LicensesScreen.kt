package me.azraftaohid.miniclient.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.azraftaohid.miniclient.ui.common.GroupPosition
import me.azraftaohid.miniclient.ui.common.GroupedSheetItem
import me.azraftaohid.miniclient.ui.common.StatusPill
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

/** The libraries, scripts and fonts in the app, and their licenses. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LicensesScreen(viewModel: LicensesViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val sections by viewModel.sections.collectAsStateWithLifecycle()
    val background = MaterialTheme.colorScheme.background
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    scrolledContainerColor = background,
                ),
                title = {
                    Text(
                        "Open source licenses",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onBack, Modifier.testTag("licenses_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        sections?.let { LicenseList(it, Modifier.padding(padding)) }
    }
}

/** More than one entry can be open. Closing another one above would move the list under the finger. */
@Composable
private fun LicenseList(sections: List<LicenseSection>, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf(emptySet<String>()) }
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxSize().testTag("licenses_list"),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            sections.forEach { section ->
                item {
                    Text(
                        section.title,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 8.dp)
                            .semantics { heading() },
                    )
                }
                val lastEntryIndex = section.entries.lastIndex
                section.entries.forEachIndexed { entryIndex, entry ->
                    val isOpen = entry.name in open
                    val hasParagraphs = isOpen && entry.paragraphs.isNotEmpty()
                    val isFirstRow = entryIndex == 0
                    val isLastRow = entryIndex == lastEntryIndex && !hasParagraphs
                    val entryPosition = when {
                        isFirstRow && isLastRow -> GroupPosition.SINGLE
                        isFirstRow -> GroupPosition.FIRST
                        isLastRow -> GroupPosition.LAST
                        else -> GroupPosition.MIDDLE
                    }
                    item {
                        GroupedSheetItem(
                            position = entryPosition,
                            dividerIndentStart = 16.dp,
                            dividerIndentEnd = 16.dp,
                            showTopDivider = entryIndex > 0,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        ) {
                            EntryRow(
                                entry = entry,
                                isOpen = isOpen,
                                onClick = { open = if (isOpen) open - entry.name else open + entry.name },
                            )
                        }
                    }
                    // One item each, because drawing a whole license at once would make scrolling stutter.
                    if (hasParagraphs) {
                        val lastParagraphIndex = entry.paragraphs.lastIndex
                        itemsIndexed(entry.paragraphs) { paragraphIndex, paragraph ->
                            val isLast = entryIndex == lastEntryIndex && paragraphIndex == lastParagraphIndex
                            GroupedSheetItem(
                                position = if (isLast) GroupPosition.LAST else GroupPosition.MIDDLE,
                                showTopDivider = false,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            ) {
                                Paragraph(paragraph, extraBottomPadding = paragraphIndex == lastParagraphIndex)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EntryRow(entry: LicenseEntry, isOpen: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                onClickLabel = if (isOpen) "Hide the license" else "Show the license",
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { stateDescription = if (isOpen) "Expanded" else "Collapsed" }
            .testTag("license_${entry.name}")
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                listOfNotNull(entry.name, entry.version).joinToString(" "),
                style = MaterialTheme.typography.titleMedium,
            )
            listOfNotNull(entry.copyright, entry.note).forEach {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            StatusPill(
                text = entry.license,
                containerColor = colors.primaryContainer,
                contentColor = colors.onPrimaryContainer,
                borderColor = MiniClientTheme.palette.primaryBorder,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Icon(
            if (isOpen) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            // The state above says the same.
            contentDescription = null,
            tint = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun Paragraph(text: String, extraBottomPadding: Boolean) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = if (extraBottomPadding) 16.dp else 10.dp),
    )
}
