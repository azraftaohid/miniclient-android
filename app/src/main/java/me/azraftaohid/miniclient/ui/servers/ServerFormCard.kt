package me.azraftaohid.miniclient.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.azraftaohid.miniclient.ui.common.CompactPillButton
import me.azraftaohid.miniclient.ui.common.ExpressiveCard
import me.azraftaohid.miniclient.ui.common.PasswordField
import me.azraftaohid.miniclient.ui.common.PrimaryPillButton
import me.azraftaohid.miniclient.ui.common.ServerErrorCard
import me.azraftaohid.miniclient.ui.common.UserField
import me.azraftaohid.miniclient.ui.theme.MonoFontFamily

private val fieldShape = RoundedCornerShape(14.dp)

@Composable
internal fun ServerFormCard(
    form: ServerForm,
    isConnecting: Boolean,
    failure: ConnectionFailure?,
    viewModel: ServersViewModel,
    modifier: Modifier = Modifier,
) {
    val isNew = form.serverId == null
    val submit = { if (form.address.isNotBlank()) viewModel.submitForm() }
    val colors = MaterialTheme.colorScheme
    ExpressiveCard(modifier.fillMaxWidth().testTag("server_form")) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (isNew) "Add server" else "Edit server", style = MaterialTheme.typography.titleLarge)
            AddressField(form, !isConnecting, { address -> viewModel.changeForm { it.copy(address = address) } }, submit)
            OutlinedTextField(
                value = form.name,
                onValueChange = { name -> viewModel.changeForm { it.copy(name = name) } },
                label = { Text("Name (optional)") },
                singleLine = true,
                enabled = !isConnecting,
                shape = fieldShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.primary,
                    unfocusedBorderColor = colors.outline,
                ),
                keyboardOptions = KeyboardOptions(
                    imeAction = if (form.showsCredentials) ImeAction.Next else ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().testTag("name_field"),
            )
            if (form.showsCredentials) {
                UserField(
                    form.user, { user -> viewModel.changeForm { it.copy(user = user) } },
                    Modifier.fillMaxWidth(), !isConnecting,
                )
                PasswordField(
                    form.password, submit, Modifier.fillMaxWidth(), !isConnecting,
                )
            } else {
                TextButton(
                    onClick = { viewModel.changeForm { it.copy(showsCredentials = true) } },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Add user name and password")
                }
            }
            if (failure != null) ServerErrorCard(failure.error, failure.address, viewModel::updateToHttps)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isConnecting) {
                    ConnectingLabel(Modifier.weight(1f))
                    CompactPillButton(
                        text = "Stop",
                        onClick = viewModel::cancelConnection,
                        containerColor = colors.surfaceContainer,
                        contentColor = colors.onSurface,
                        borderColor = colors.outline,
                    )
                } else {
                    TextButton(
                        onClick = viewModel::closeForm,
                        modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant),
                    ) { Text("Cancel") }
                    PrimaryPillButton(
                        text = if (isNew) "Connect" else "Save",
                        onClick = submit,
                        enabled = form.address.isNotBlank(),
                        modifier = Modifier.testTag("submit_server"),
                    )
                }
            }
        }
    }
}

@Composable
private fun AddressField(form: ServerForm, enabled: Boolean, onChange: (String) -> Unit, onDone: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(
        value = form.address,
        onValueChange = onChange,
        label = { Text("Address") },
        placeholder = { Text("192.168.1.10:8080") },
        singleLine = true,
        enabled = enabled,
        isError = form.isAddressInvalid,
        shape = fieldShape,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.primary,
            unfocusedBorderColor = colors.outline,
        ),
        supportingText = {
            Text(
                if (form.isAddressInvalid) "This is not the address of a server."
                else "Without http:// or https://, HTTPS is tried first.",
            )
        },
        // The address can contain a password, so the keyboard must not learn it.
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = MonoFontFamily, fontSize = 14.sp),
        modifier = Modifier.fillMaxWidth().testTag("address_field"),
    )
}
