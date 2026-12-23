package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.R
import com.example.data.local.ServerProfile
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.viewmodel.ConnectUiState
import kotlinx.coroutines.flow.distinctUntilChanged
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.keepVisibleAboveKeyboard(
    listState: LazyListState,
    extraBottomPadding: Dp = 56.dp
): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var isFocused by remember { mutableStateOf(false) }
    var fieldSize by remember { mutableStateOf(IntSize.Zero) }
    val extraBottomPx = with(LocalDensity.current) { extraBottomPadding.toPx() }

    LaunchedEffect(isFocused) {
        if (isFocused) {
            snapshotFlow { listState.layoutInfo.viewportSize.height }
                .distinctUntilChanged()
                .collect {
                    val targetRect = if (fieldSize.width > 0 && fieldSize.height > 0) {
                        Rect(
                            left = 0f,
                            top = 0f,
                            right = fieldSize.width.toFloat(),
                            bottom = fieldSize.height.toFloat() + extraBottomPx
                        )
                    } else {
                        null
                    }
                    requester.bringIntoView(targetRect)
                }
        }
    }

    return this
        .bringIntoViewRequester(requester)
        .onSizeChanged { fieldSize = it }
        .onFocusChanged { isFocused = it.isFocused }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectScreen(
    state: ConnectUiState,
    savedServers: List<ServerProfile>,
    activeServerUrl: String?,
    onUrlChange: (String) -> Unit,
    onLabelChange: (String) -> Unit,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onAllowInsecureTlsChange: (Boolean) -> Unit,
    onConnectClick: () -> Unit,
    onClearForm: () -> Unit,
    onSelectSavedServer: (ServerProfile) -> Unit,
    onEditSavedServer: (ServerProfile) -> Unit,
    onDeleteSavedServer: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var showAdvancedAuth by rememberSaveable {
        mutableStateOf(
            state.usernameInput.isNotEmpty() || state.passwordInput.isNotEmpty() || state.allowInsecureTls
        )
    }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                HeroBannerCard()
            }

            item {
                ElevatedCard(
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (state.editingProfileId != 0L) "Edit Endpoint" else "Connect to miniserve",
                                style = MaterialTheme.typography.titleLarge
                            )
                            if (state.editingProfileId != 0L) {
                                TextButton(onClick = onClearForm) {
                                    Text("Cancel Edit")
                                }
                            }
                        }

                        OutlinedTextField(
                            value = state.urlInput,
                            onValueChange = onUrlChange,
                            label = { Text("Endpoint URL") },
                            placeholder = { Text("http://192.168.1.10:8080") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.CloudQueue,
                                    contentDescription = "Server URL"
                                )
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(onDone = { onConnectClick() }),
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = JetBrainsMonoFontFamily
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .keepVisibleAboveKeyboard(listState)
                                .testTag("endpoint_url_input")
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(
                                "Emulator Host" to "http://10.0.2.2:8080",
                                "Localhost" to "http://127.0.0.1:8080",
                                "LAN Template" to "http://192.168.1.100:8080"
                            ).forEach { (chipLabel, presetUrl) ->
                                AssistChip(
                                    onClick = { onUrlChange(presetUrl) },
                                    label = { Text(chipLabel) },
                                    modifier = Modifier.testTag("preset_chip_${chipLabel.lowercase().replace(' ', '_')}")
                                )
                            }
                        }

                        OutlinedTextField(
                            value = state.labelInput,
                            onValueChange = onLabelChange,
                            label = { Text("Nickname (optional)") },
                            placeholder = { Text("Home NAS, Dev Box, etc.") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(
                                imeAction = if (showAdvancedAuth) ImeAction.Next else ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(onDone = { onConnectClick() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .keepVisibleAboveKeyboard(listState)
                                .testTag("endpoint_label_input")
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .clickable { showAdvancedAuth = !showAdvancedAuth }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = "Basic Auth & TLS Options",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                            Icon(
                                imageVector = if (showAdvancedAuth) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                contentDescription = if (showAdvancedAuth) "Hide options" else "Show options",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        AnimatedVisibility(visible = showAdvancedAuth) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = state.usernameInput,
                                    onValueChange = onUsernameChange,
                                    label = { Text("Username (--auth)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .keepVisibleAboveKeyboard(listState, extraBottomPadding = 72.dp)
                                        .testTag("auth_username_input")
                                )

                                OutlinedTextField(
                                    value = state.passwordInput,
                                    onValueChange = onPasswordChange,
                                    label = { Text("Password") },
                                    singleLine = true,
                                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(onDone = { onConnectClick() }),
                                    trailingIcon = {
                                        IconButton(onClick = { showPassword = !showPassword }) {
                                            Icon(
                                                imageVector = if (showPassword) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                                contentDescription = if (showPassword) "Hide password" else "Show password"
                                            )
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .keepVisibleAboveKeyboard(listState, extraBottomPadding = 112.dp)
                                        .testTag("auth_password_input")
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Security,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Column {
                                            Text(
                                                text = "Allow self-signed HTTPS",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Text(
                                                text = "For local miniserve instances using --tls-cert",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    Switch(
                                        checked = state.allowInsecureTls,
                                        onCheckedChange = onAllowInsecureTlsChange,
                                        modifier = Modifier.testTag("allow_insecure_tls_switch")
                                    )
                                }
                            }
                        }

                        if (!state.errorMessage.isNullOrBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ErrorOutline,
                                        contentDescription = "Connection error",
                                        tint = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Text(
                                        text = state.errorMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = onConnectClick,
                            enabled = !state.isConnecting && state.urlInput.isNotBlank(),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("connect_submit_button")
                        ) {
                            if (state.isConnecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text("Connecting…")
                            } else {
                                Text("Connect & Browse")
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "Saved Endpoints",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                )
            }

            if (savedServers.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        ),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "No saved endpoints yet",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "Enter your miniserve server address above (for example http://192.168.1.42:8080) to connect and save it here for one-tap access.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(savedServers, key = { it.id }) { profile ->
                    SavedServerCard(
                        profile = profile,
                        isActive = activeServerUrl == profile.baseUrl,
                        onConnect = { onSelectSavedServer(profile) },
                        onEdit = { onEditSavedServer(profile) },
                        onDelete = { onDeleteSavedServer(profile.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroBannerCard() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(152.dp)
            .clip(MaterialTheme.shapes.large)
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_endpoint_hero),
            contentDescription = "MiniClient endpoint illustration",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xE60D1017),
                            Color(0xAA0D1017),
                            Color(0x330D1017)
                        )
                    )
                )
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp),
            verticalArrangement = Arrangement.Bottom
        ) {
            Text(
                text = "MiniClient",
                style = MaterialTheme.typography.headlineMedium,
                color = Color(0xFFE6E1CF),
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Browse, view, upload, download & edit files served by miniserve",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFB3B9C5)
            )
        }
    }
}

@Composable
private fun SavedServerCard(
    profile: ServerProfile,
    isActive: Boolean,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val dateLabel = remember(profile.lastConnectedAt) {
        SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(profile.lastConnectedAt))
    }

    ElevatedCard(
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("saved_server_card_${profile.id}")
            .clickable(onClick = onConnect)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = profile.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isActive) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "ACTIVE",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (profile.username.isNotBlank()) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = "Protected with Basic Auth",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Text(
                    text = profile.baseUrl,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Last path ${profile.lastPath} • $dateLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.testTag("edit_server_${profile.id}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "Edit ${profile.name}"
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_server_${profile.id}")
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "Remove ${profile.name}",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
