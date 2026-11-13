package com.example.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.ImageLoader
import coil.compose.SubcomposeAsyncImage
import com.example.data.local.ThemeMode
import com.example.data.local.UserSettings
import com.example.data.model.ViewerKind
import com.example.ui.components.MarkdownDocumentView
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.viewmodel.ViewerUiState
import com.example.util.FileTypeUtils
import com.example.util.SyntaxHighlighter
import java.io.File

private enum class MarkdownTab {
    RENDERED,
    SOURCE,
    SERVER_HTML
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewerScreen(
    state: ViewerUiState,
    settings: UserSettings,
    imageLoader: ImageLoader,
    onBack: () -> Unit,
    onEditClick: () -> Unit,
    onDownloadClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val isDark = when (settings.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    var wordWrap by remember(settings.wordWrapInViewer) { mutableStateOf(settings.wordWrapInViewer) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var mdTab by remember { mutableStateOf(MarkdownTab.RENDERED) }

    val canEdit = !state.uploadAction.isNullOrBlank() &&
        FileTypeUtils.isEditableText(state.fileName, state.contentType)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = {
                    Column {
                        Text(
                            text = state.fileName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val sub = listOfNotNull(state.sizeDisplay, state.modifiedDate).joinToString(" • ")
                        if (sub.isNotBlank()) {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("viewer_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    if (state.viewerKind == ViewerKind.CODE || (state.viewerKind == ViewerKind.MARKDOWN && mdTab == MarkdownTab.SOURCE)) {
                        IconButton(
                            onClick = { showSearch = !showSearch },
                            modifier = Modifier.testTag("viewer_search_button")
                        ) {
                            Icon(Icons.Filled.Search, contentDescription = "Find in file")
                        }
                        IconButton(
                            onClick = { wordWrap = !wordWrap },
                            modifier = Modifier.testTag("viewer_wrap_button")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.WrapText,
                                contentDescription = "Toggle word wrap",
                                tint = if (wordWrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    if (canEdit) {
                        IconButton(
                            onClick = onEditClick,
                            modifier = Modifier.testTag("viewer_edit_button")
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = "Edit file")
                        }
                    }
                    IconButton(
                        onClick = onDownloadClick,
                        modifier = Modifier.testTag("viewer_download_button")
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = "Download file")
                    }
                    IconButton(
                        onClick = {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, state.fileUrl)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(shareIntent, "Share link"))
                            }
                        },
                        modifier = Modifier.testTag("viewer_share_button")
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = "Share link")
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            when {
                state.isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = "Loading ${state.fileName}…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                !state.errorMessage.isNullOrBlank() -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ElevatedCard(
                            modifier = Modifier
                                .padding(24.dp)
                                .widthIn(max = 460.dp)
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "Unable to Preview File",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = state.errorMessage,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Button(onClick = onDownloadClick) {
                                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Download Instead")
                                }
                            }
                        }
                    }
                }

                state.viewerKind == ViewerKind.MARKDOWN -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 860.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = mdTab == MarkdownTab.RENDERED,
                                onClick = { mdTab = MarkdownTab.RENDERED },
                                label = { Text("Rendered") },
                                modifier = Modifier.testTag("md_tab_rendered")
                            )
                            FilterChip(
                                selected = mdTab == MarkdownTab.SOURCE,
                                onClick = { mdTab = MarkdownTab.SOURCE },
                                label = { Text("Source") },
                                modifier = Modifier.testTag("md_tab_source")
                            )
                            if (!state.serverRenderedHtml.isNullOrBlank()) {
                                FilterChip(
                                    selected = mdTab == MarkdownTab.SERVER_HTML,
                                    onClick = { mdTab = MarkdownTab.SERVER_HTML },
                                    label = { Text("Server View") },
                                    modifier = Modifier.testTag("md_tab_server")
                                )
                            }
                        }

                        when (mdTab) {
                            MarkdownTab.RENDERED -> {
                                MarkdownDocumentView(
                                    markdown = state.rawText.orEmpty(),
                                    isDark = isDark,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(16.dp)
                                )
                            }
                            MarkdownTab.SOURCE -> {
                                CodeViewerBody(
                                    text = state.rawText.orEmpty(),
                                    fileName = state.fileName,
                                    isDark = isDark,
                                    wordWrap = wordWrap,
                                    showLineNumbers = settings.showLineNumbers,
                                    showSearch = showSearch,
                                    searchQuery = searchQuery,
                                    onSearchQueryChange = { searchQuery = it },
                                    onCloseSearch = {
                                        showSearch = false
                                        searchQuery = ""
                                    },
                                    onCopyAll = { clipboard.setText(AnnotatedString(state.rawText.orEmpty())) }
                                )
                            }
                            MarkdownTab.SERVER_HTML -> {
                                AndroidView(
                                    factory = { ctx ->
                                        WebView(ctx).also { webView ->
                                            webView.settings.javaScriptEnabled = false
                                        }
                                    },
                                    update = { webView ->
                                        webView.loadDataWithBaseURL(
                                            state.fileUrl,
                                            state.serverRenderedHtml.orEmpty(),
                                            "text/html",
                                            "utf-8",
                                            null
                                        )
                                    },
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                    }
                }

                state.viewerKind == ViewerKind.CODE -> {
                    CodeViewerBody(
                        text = state.rawText.orEmpty(),
                        fileName = state.fileName,
                        isDark = isDark,
                        wordWrap = wordWrap,
                        showLineNumbers = settings.showLineNumbers,
                        showSearch = showSearch,
                        searchQuery = searchQuery,
                        onSearchQueryChange = { searchQuery = it },
                        onCloseSearch = {
                            showSearch = false
                            searchQuery = ""
                        },
                        onCopyAll = { clipboard.setText(AnnotatedString(state.rawText.orEmpty())) },
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 960.dp)
                    )
                }

                state.viewerKind == ViewerKind.IMAGE -> {
                    ZoomableImageViewer(
                        imageUrl = state.fileUrl,
                        contentDescription = state.fileName,
                        imageLoader = imageLoader
                    )
                }

                state.viewerKind == ViewerKind.PDF && state.pdfCacheFile != null -> {
                    PdfDocumentViewer(pdfFile = state.pdfCacheFile)
                }

                else -> {
                    BinaryOrMediaCard(
                        state = state,
                        onDownloadClick = onDownloadClick,
                        onOpenExternal = {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(state.fileUrl)).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(intent) }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeViewerBody(
    text: String,
    fileName: String,
    isDark: Boolean,
    wordWrap: Boolean,
    showLineNumbers: Boolean,
    showSearch: Boolean,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onCloseSearch: () -> Unit,
    onCopyAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val language = remember(fileName) { FileTypeUtils.detectLanguage(fileName) }
    val highlighted = remember(text, language, isDark, searchQuery) {
        SyntaxHighlighter.highlight(text, language, isDark, searchQuery)
    }
    val lines = remember(text) { text.split("\n") }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()

    Column(modifier = modifier.fillMaxSize()) {
        AnimatedVisibility(visible = showSearch) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = { Text("Highlight text in file…") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = onCloseSearch) {
                            Icon(Icons.Filled.Close, contentDescription = "Close find bar")
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("viewer_find_input")
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${language.uppercase()} • ${lines.size} lines",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = onCopyAll,
                modifier = Modifier.testTag("viewer_copy_all_button")
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy All")
            }
        }

        SelectionContainer(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(vScroll)
                .then(if (wordWrap) Modifier else Modifier.horizontalScroll(hScroll))
                .padding(14.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth()) {
                if (showLineNumbers) {
                    val gutterText = remember(lines.size) {
                        (1..lines.size).joinToString("\n")
                    }
                    Text(
                        text = gutterText,
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(end = 14.dp)
                    )
                }
                Text(
                    text = highlighted,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun ZoomableImageViewer(
    imageUrl: String,
    contentDescription: String,
    imageLoader: ImageLoader
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.92f))
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 6f)
                    scale = newScale
                    offset = if (newScale > 1f) offset + pan else Offset.Zero
                }
            },
        contentAlignment = Alignment.Center
    ) {
        SubcomposeAsyncImage(
            model = imageUrl,
            imageLoader = imageLoader,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            loading = {
                CircularProgressIndicator(color = Color.White)
            },
            error = {
                Text(
                    text = "Failed to load image preview",
                    color = Color.White
                )
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y
                )
        )
    }
}

@Composable
private fun PdfDocumentViewer(pdfFile: File) {
    var pageIndex by remember { mutableIntStateOf(0) }
    var pageCount by remember { mutableIntStateOf(0) }
    var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }

    val rendererHolder = remember(pdfFile) {
        runCatching {
            val fd = ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(fd)
            pageCount = renderer.pageCount
            fd to renderer
        }.getOrNull()
    }

    DisposableEffect(rendererHolder) {
        onDispose {
            runCatching {
                rendererHolder?.second?.close()
                rendererHolder?.first?.close()
            }
        }
    }

    DisposableEffect(rendererHolder, pageIndex) {
        val renderer = rendererHolder?.second
        if (renderer != null && renderer.pageCount > 0) {
            val safeIndex = pageIndex.coerceIn(0, renderer.pageCount - 1)
            val page = renderer.openPage(safeIndex)
            val width = (page.width * 2).coerceIn(600, 2200)
            val height = (page.height * 2).coerceIn(600, 3200)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            page.close()
            renderedBitmap = bmp
        }
        onDispose { }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 840.dp)
    ) {
        if (rendererHolder == null || pageCount == 0) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Unable to render PDF document.")
            }
        } else {
            Surface(
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { if (pageIndex > 0) pageIndex-- },
                        enabled = pageIndex > 0
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous page")
                    }
                    Text(
                        text = "Page ${pageIndex + 1} of $pageCount",
                        style = MaterialTheme.typography.labelLarge
                    )
                    IconButton(
                        onClick = { if (pageIndex < pageCount - 1) pageIndex++ },
                        enabled = pageIndex < pageCount - 1
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next page")
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                renderedBitmap?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "PDF page ${pageIndex + 1}",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.White, RoundedCornerShape(8.dp))
                    )
                }
            }
        }
    }
}

@Composable
private fun BinaryOrMediaCard(
    state: ViewerUiState,
    onDownloadClick: () -> Unit,
    onOpenExternal: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        ElevatedCard(
            shape = MaterialTheme.shapes.large,
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 460.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = state.fileName,
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = if (state.viewerKind == ViewerKind.MEDIA) {
                        "Media file hosted on miniserve. Download for offline playback or open externally."
                    } else {
                        "Binary file preview is not supported inline. Download to your device Downloads folder."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider()
                Text(
                    text = state.relativePath,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                    color = MaterialTheme.colorScheme.secondary
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onDownloadClick,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Download")
                    }
                    OutlinedButton(
                        onClick = onOpenExternal,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open URL")
                    }
                }
            }
        }
    }
}
