package me.azraftaohid.miniclient

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import me.azraftaohid.miniclient.ui.MiniClientUi

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val graph = (application as MiniClientApp).graph
        setContent { MiniClientUi(graph) }
    }
}
