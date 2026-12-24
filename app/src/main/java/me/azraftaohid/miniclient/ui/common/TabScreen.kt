package me.azraftaohid.miniclient.ui.common

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** The frame of a screen that belongs to a tab. The navigation around it already keeps clear of the system bars. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabScreen(title: String, modifier: Modifier = Modifier, content: @Composable (PaddingValues) -> Unit) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = { TopAppBar(title = { Text(title) }, windowInsets = WindowInsets(0, 0, 0, 0)) },
        content = content,
    )
}
