package me.azraftaohid.miniclient.ui.servers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.ui.common.PasswordField
import me.azraftaohid.miniclient.ui.common.ServerErrorCard
import me.azraftaohid.miniclient.ui.common.UserField
import me.azraftaohid.miniclient.ui.theme.JetBrainsMonoFontFamily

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
    ElevatedCard(modifier.fillMaxWidth().testTag("server_form"), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (isNew) "Add server" else "Edit server", style = MaterialTheme.typography.titleLarge)
            AddressField(form, !isConnecting, { address -> viewModel.changeForm { it.copy(address = address) } }, submit)
            OutlinedTextField(
                value = form.name,
                onValueChange = { name -> viewModel.changeForm { it.copy(name = name) } },
                label = { Text("Name (optional)") },
                singleLine = true,
                enabled = !isConnecting,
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
                TextButton(onClick = { viewModel.changeForm { it.copy(showsCredentials = true) } }) {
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
                    TextButton(viewModel::cancelConnection) { Text("Stop") }
                } else {
                    TextButton(viewModel::closeForm) { Text("Cancel") }
                    Button(submit, enabled = form.address.isNotBlank(), modifier = Modifier.testTag("submit_server")) {
                        Text(if (isNew) "Connect" else "Save")
                    }
                }
            }
        }
    }
}

@Composable
private fun AddressField(form: ServerForm, enabled: Boolean, onChange: (String) -> Unit, onDone: () -> Unit) {
    OutlinedTextField(
        value = form.address,
        onValueChange = onChange,
        label = { Text("Address") },
        placeholder = { Text("192.168.1.10:8080") },
        singleLine = true,
        enabled = enabled,
        isError = form.isAddressInvalid,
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
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = JetBrainsMonoFontFamily),
        modifier = Modifier.fillMaxWidth().testTag("address_field"),
    )
}
