package me.azraftaohid.miniclient.ui.common

import me.azraftaohid.miniclient.core.RemotePath

/** Why this cannot be the name of a new file or folder, or null. An empty name is only unfinished. */
internal fun nameProblem(name: String): String? = when {
    name.isEmpty() -> null
    // miniserve would read a backslash as a slash.
    '/' in name || '\\' in name -> "A name cannot contain / or \\."
    !RemotePath.isValidName(name) -> "This name cannot be used."
    else -> null
}

/** Whether [name] can be used as it is. */
internal fun isUsableName(name: String): Boolean = name.isNotBlank() && nameProblem(name) == null
