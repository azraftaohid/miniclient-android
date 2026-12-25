package me.azraftaohid.miniclient.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** Asks for the user name and password of a server. The keyboard does not learn the password (`SEC-05`). */
@Composable
fun PasswordDialog(
    address: String,
    user: String,
    wasRefused: Boolean,
    onSubmit: (user: String, password: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var typedUser by rememberSaveable { mutableStateOf(user) }
    val password = remember { TextFieldState() }
    val canSubmit = typedUser.isNotEmpty() || password.text.isNotEmpty()
    val submit = { if (canSubmit) onSubmit(typedUser, password.text.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Password needed") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (wasRefused) "The user name or password for $address is wrong."
                    else "Enter the user name and password for $address.",
                    color = if (wasRefused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                UserField(typedUser, { typedUser = it }, Modifier.fillMaxWidth())
                PasswordField(password, submit, Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(submit, enabled = canSubmit) { Text("Connect") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        modifier = Modifier.testTag("password_dialog"),
    )
}

@Composable
fun UserField(user: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedTextField(
        value = user,
        onValueChange = onChange,
        label = { Text("User name") },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
        modifier = modifier.testTag("user_field"),
    )
}

/**
 * Hides the password until the user asks to see it. [password] must not be put in saved state, because
 * Android writes that to the disk (`INV-1`).
 */
@Composable
fun PasswordField(
    password: TextFieldState,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var isVisible by remember { mutableStateOf(false) }
    OutlinedSecureTextField(
        state = password,
        label = { Text("Password") },
        enabled = enabled,
        textObfuscationMode = if (isVisible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = { onDone() },
        trailingIcon = {
            IconButton(onClick = { isVisible = !isVisible }) {
                if (isVisible) {
                    Icon(Icons.Filled.VisibilityOff, contentDescription = "Hide password")
                } else {
                    Icon(Icons.Filled.Visibility, contentDescription = "Show password")
                }
            }
        },
        // The secure field hides the password only on the screen. Accessibility services would still get it.
        modifier = modifier.testTag("password_field").semantics {
            if (!isVisible) editableText = AnnotatedString("•".repeat(password.text.length))
        },
    )
}
