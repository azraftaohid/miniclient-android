package me.azraftaohid.miniclient.ui.servers

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import me.azraftaohid.miniclient.R
import me.azraftaohid.miniclient.ui.common.EmptyState
import me.azraftaohid.miniclient.ui.common.TabScreen

/** A placeholder until S-9. */
@Composable
fun ServersScreen(modifier: Modifier = Modifier) {
    TabScreen("Servers", modifier) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            Image(
                painter = painterResource(R.drawable.img_endpoint_hero),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().height(152.dp).clip(MaterialTheme.shapes.large),
            )
            EmptyState("No servers yet", "Adding servers is not possible in this version yet.")
        }
    }
}
