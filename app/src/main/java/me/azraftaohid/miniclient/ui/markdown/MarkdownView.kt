package me.azraftaohid.miniclient.ui.markdown

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.ViewGroup.LayoutParams
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.azraftaohid.miniclient.core.RemotePath
import me.azraftaohid.miniclient.core.ServerException
import me.azraftaohid.miniclient.files.RemoteLink
import me.azraftaohid.miniclient.ui.common.TonalPillButton
import me.azraftaohid.miniclient.ui.theme.MiniClientTheme

/** A document that ends the web view's process this often is not tried again by itself. */
private const val MAX_CRASHES = 2

/**
 * Shows Markdown like miniserve does (`OD-16`). It is the only renderer in the app.
 *
 * @param isPreview whether the page is only as high as its text, up to the limit in [modifier]. Otherwise it fills
 *   the space and scrolls by itself.
 */
@Composable
internal fun MarkdownView(
    text: String,
    source: MarkdownSource,
    onOpenFile: (RemotePath) -> Unit,
    onOpenFolder: (RemotePath) -> Unit,
    modifier: Modifier = Modifier,
    isPreview: Boolean = false,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val openFile by rememberUpdatedState(onOpenFile)
    val openFolder by rememberUpdatedState(onOpenFolder)

    var baseUrl by remember(source.key) { mutableStateOf<String?>(null) }
    var message by remember(source.key) { mutableStateOf<String?>(null) }
    var hasExternalImages by remember(source.key) { mutableStateOf(false) }
    var mayLoadExternal by rememberSaveable(source.key) { mutableStateOf(false) }
    var position by rememberSaveable(source.key) { mutableFloatStateOf(0f) }
    var crashes by remember(source.key) { mutableIntStateOf(0) }
    var opening by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(source.key) {
        baseUrl = try {
            source.url()
        } catch (_: ServerException) {
            // The text is there, so show it. Relative addresses lead nowhere then.
            ""
        }
    }

    fun openExternal(url: String) = try {
        uriHandler.openUri(url)
    } catch (_: IllegalArgumentException) {
        message = "No app can open this link."
    }

    fun open(url: String) {
        message = null
        opening?.cancel()
        when {
            url.startsWith("mailto:", ignoreCase = true) -> openExternal(url)
            !isWebAddress(url) -> message = "This link was not opened, because it does not lead to a web page or file."
            else -> opening = scope.launch {
                try {
                    when (val link = source.resolve(url)) {
                        is RemoteLink.File -> openFile(link.path)
                        is RemoteLink.Folder -> openFolder(link.path)
                        is RemoteLink.External -> openExternal(link.url)
                    }
                } catch (e: ServerException) {
                    message = e.error.message
                }
            }
        }
    }

    Column(modifier) {
        message?.let { Notice(it, "markdown_message", onDismiss = { message = null }) }
        if (hasExternalImages && !mayLoadExternal) {
            val colors = MaterialTheme.colorScheme
            Notice("Images from other sites are not shown.", "markdown_external_images") {
                TonalPillButton(
                    text = "Load external images",
                    onClick = { mayLoadExternal = true },
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                    borderColor = MiniClientTheme.palette.primaryBorder,
                    modifier = Modifier.testTag("markdown_load_images"),
                )
            }
        }
        val url = baseUrl ?: return@Column
        if (crashes >= MAX_CRASHES) {
            val colors = MaterialTheme.colorScheme
            Notice("This document cannot be rendered on this phone.", "markdown_failed") {
                TonalPillButton(
                    text = "Try again",
                    onClick = { crashes = 0 },
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                    borderColor = MiniClientTheme.palette.primaryBorder,
                )
            }
            return@Column
        }
        // Another document, or a crash, gets a new web view.
        key(source.key, crashes) {
            val context = LocalContext.current
            val page = remember {
                MarkdownPage(
                    context, source, isPreview, position,
                    onLink = ::open,
                    onExternalImage = { hasExternalImages = true },
                    onScroll = { position = it },
                    onCrash = { crashes++ },
                )
            }
            AndroidView(
                factory = { page.view },
                modifier = Modifier.weight(1f, fill = !isPreview).fillMaxWidth().testTag("markdown_view"),
                onRelease = { page.close() },
                update = { page.show(text, url, isDark, mayLoadExternal) },
            )
        }
    }
}

@Composable
private fun Notice(
    text: String,
    tag: String,
    onDismiss: (() -> Unit)? = null,
    action: @Composable () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outline),
    ) {
        // With a large font, a long button gets its own line instead of all the space.
        FlowRow(
            Modifier.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp).testTag(tag)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            action()
            if (onDismiss != null) {
                IconButton(onDismiss) { Icon(Icons.Filled.Close, contentDescription = "Dismiss") }
            }
        }
    }
}

/** Otherwise Android writes the addresses in a document to its log, with any password that they contain (`INV-1`). */
private object SilentConsole : WebChromeClient() {
    override fun onConsoleMessage(message: ConsoleMessage): Boolean = true
}

/**
 * The web view with the bundled page. It is in a frame, because one whose process is gone must leave its parent.
 *
 * @param start how far to scroll down at first, from 0 to 1
 * @param onLink receives the address of a link that the user tapped
 * @param onExternalImage called on a background thread
 * @param onScroll receives how far the page is scrolled down, from 0 to 1
 */
private class MarkdownPage(
    private val context: Context,
    source: MarkdownSource,
    isPreview: Boolean,
    start: Float,
    private val onLink: (String) -> Unit,
    onExternalImage: () -> Unit,
    private val onScroll: (Float) -> Unit,
    private val onCrash: () -> Unit,
) {
    private class Shown(val text: String, val baseUrl: String, val isDark: Boolean)

    private val requests = PageRequests(source, { context.assets.open("markdown/$it") }, onExternalImage)
    private var isReady = false
    private var wanted: Shown? = null
    private var shown: Shown? = null
    private var webView: WebView? = createWebView()
    val view = FrameLayout(context)

    private var position = start

    init {
        val height = if (isPreview) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT
        view.addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, height))
        webView?.loadUrl(PAGE_URL)
    }

    // The bundled page needs its script. Its content policy allows no other (INV-7).
    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView() = WebView(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        webViewClient = Client()
        webChromeClient = SilentConsole
        settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            // A second barrier, in case a request does not reach PageRequests.
            blockNetworkLoads = true
            safeBrowsingEnabled = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setGeolocationEnabled(false)
        }
        setOnScrollChangeListener { _, _, y, _, _ ->
            // The page cannot be zoomed, so its scale is that of the screen.
            val range = contentHeight * context.resources.displayMetrics.density - height
            if (isReady && range > 0) {
                position = (y / range).coerceIn(0f, 1f)
                onScroll(position)
            }
        }
    }

    fun show(text: String, baseUrl: String, isDark: Boolean, mayLoadExternal: Boolean) {
        val isNewlyAllowed = mayLoadExternal && !requests.mayLoadExternal
        requests.mayLoadExternal = mayLoadExternal
        wanted = Shown(text, baseUrl, isDark)
        render()
        if (isNewlyAllowed && isReady) webView?.evaluateJavascript("MiniMarkdown.reloadImages()", null)
    }

    private fun render() {
        val next = wanted ?: return
        val last = shown
        if (!isReady) return
        val theme = if (next.isDark) "dark" else "light"
        if (last != null && last.text == next.text && last.baseUrl == next.baseUrl) {
            if (last.isDark != next.isDark) webView?.evaluateJavascript("MiniMarkdown.setTheme('$theme')", null)
        } else {
            val options = buildJsonObject {
                put("baseUrl", next.baseUrl)
                put("theme", theme)
                put("position", position)
            }
            // The document is only ever a string for the bundled script, never part of the page or of a script.
            webView?.evaluateJavascript("MiniMarkdown.render(${Json.encodeToString(next.text)}, $options)", null)
        }
        shown = next
    }

    fun close() {
        requests.close()
        webView?.let {
            view.removeView(it)
            it.destroy()
        }
        webView = null
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
            requests.answer(request)

        /** The page itself never goes anywhere. */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            linkTargetOf(request.url.toString())?.let(onLink)
            return true
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (url != PAGE_URL || isReady) return
            isReady = true
            render()
        }

        /** Without this, Android would close the app too. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            isReady = false
            close()
            onCrash()
            return true
        }
    }
}
