package me.shirazu.dshmizar.ui.conversation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.shirazu.dshmizar.DocxBlock
import me.shirazu.dshmizar.DocxDocument
import me.shirazu.dshmizar.DocxRun
import me.shirazu.dshmizar.FilePreviewFailure
import me.shirazu.dshmizar.FilePreviewKind
import me.shirazu.dshmizar.FilePreviewPolicy
import me.shirazu.dshmizar.FilePreviewUiState
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.ui.Format
import me.shirazu.dshmizar.ui.LocalMizarDark
import me.shirazu.dshmizar.ui.design.Corner
import me.shirazu.dshmizar.ui.design.Space

/**
 * The delivered-file viewer as a sheet of its own.
 *
 * The header stays mounted while the body scrolls. PDF pages are rows, so the
 * renderer sees only pages that approach the viewport. DOCX has already been
 * reduced to bounded paragraphs before this Composable receives it. Source and
 * Markdown code blocks are highlighted by [SourceSyntaxHighlighter].
 *
 * @param canOpenDiff - when true (the preview path matches a workspace Git
 *   change) and [onOpenDiff] is supplied, the header shows the diff shortcut.
 * @param codeWrap - optional controlled line-wrap preference for source and
 *   Markdown code blocks; `null` keeps the sheet's own toggle state.
 * @param onCodeWrapChange - writes a controlled wrap preference.
 * @param onRetryPdfPage - optional per-page retry callback; without it a failed
 *   page stays a quiet notice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FilePreviewSheet(
    preview: FilePreviewUiState,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onShare: () -> Unit,
    onLoadPdfPage: (Int) -> Unit,
    canOpenDiff: Boolean = false,
    onOpenDiff: (() -> Unit)? = null,
    codeWrap: Boolean? = null,
    onCodeWrapChange: ((Boolean) -> Unit)? = null,
    onRetryPdfPage: ((Int) -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val controlledWrap = codeWrap != null && onCodeWrapChange != null
    var localWrap by rememberSaveable { mutableStateOf(false) }
    val effectiveWrap = if (controlledWrap) codeWrap == true else localWrap
    val toggleWrap: () -> Unit = {
        if (controlledWrap) onCodeWrapChange?.invoke(!(codeWrap == true)) else localWrap = !localWrap
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = Modifier.fillMaxHeight(0.94f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            PreviewHeader(
                preview = preview,
                onDismiss = onDismiss,
                onShare = onShare,
                canOpenDiff = canOpenDiff && onOpenDiff != null,
                onOpenDiff = onOpenDiff,
                showWrapToggle = preview.kind == FilePreviewKind.TEXT || preview.kind == FilePreviewKind.MARKDOWN,
                wrap = effectiveWrap,
                onToggleWrap = toggleWrap,
            )
            Spacer(Modifier.height(10.dp))
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                PreviewBody(
                    preview = preview,
                    onRetry = onRetry,
                    onLoadPdfPage = onLoadPdfPage,
                    onRetryPdfPage = onRetryPdfPage,
                    wrap = effectiveWrap,
                )
            }
        }
    }
}

@Composable
private fun PreviewHeader(
    preview: FilePreviewUiState,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    canOpenDiff: Boolean,
    onOpenDiff: (() -> Unit)?,
    showWrapToggle: Boolean,
    wrap: Boolean,
    onToggleWrap: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                preview.name.ifBlank { stringResource(R.string.side_page_preview) },
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                preview.path,
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (canOpenDiff && onOpenDiff != null) {
            IconButton(
                onClick = onOpenDiff,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("preview.diff"),
            ) {
                Icon(
                    Icons.Default.Compare,
                    contentDescription = stringResource(R.string.file_preview_open_diff),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (showWrapToggle) {
            val wrapState = stringResource(
                if (wrap) R.string.file_preview_wrap_on else R.string.file_preview_wrap_off,
            )
            IconButton(
                onClick = onToggleWrap,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("preview.wrap")
                    .semantics { stateDescription = wrapState },
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.WrapText,
                    contentDescription = stringResource(R.string.file_preview_wrap_toggle),
                    tint = if (wrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(
            onClick = onShare,
            enabled = !preview.loading && preview.sourceFile != null && !preview.sharing,
            modifier = Modifier.size(48.dp),
        ) {
            if (preview.sharing) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    Icons.Default.Share,
                    contentDescription = stringResource(R.string.file_preview_share),
                )
            }
        }
        IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
            Icon(
                Icons.Default.Close,
                contentDescription = stringResource(R.string.file_preview_close),
            )
        }
    }
    if (preview.shareFailure) {
        Text(
            stringResource(R.string.file_preview_share_failed),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp)
                .background(MaterialTheme.colorScheme.errorContainer, Corner.sm)
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun PreviewBody(
    preview: FilePreviewUiState,
    onRetry: () -> Unit,
    onLoadPdfPage: (Int) -> Unit,
    onRetryPdfPage: ((Int) -> Unit)?,
    wrap: Boolean,
) {
    when {
        preview.loading -> PreviewNotice(
            title = stringResource(R.string.file_preview_loading),
            showProgress = true,
        )

        preview.failure != null -> PreviewFailure(preview.failure, onRetry)
        preview.unsupported -> PreviewNotice(
            title = stringResource(R.string.file_preview_unsupported, Format.bytes(preview.byteSize)),
            showProgress = false,
        )

        preview.kind == FilePreviewKind.IMAGE -> ImagePreview(preview)
        preview.kind == FilePreviewKind.PDF -> PdfPreview(preview, onLoadPdfPage, onRetryPdfPage)
        preview.kind == FilePreviewKind.DOCX -> DocxDocumentPreview(preview.docxDocument)

        preview.kind == FilePreviewKind.MARKDOWN -> TextPreview(
            text = preview.text.orEmpty(),
            truncated = preview.truncated,
            markdown = true,
            fileName = preview.name.ifBlank { preview.path },
            byteSize = preview.byteSize,
            wrap = wrap,
        )

        preview.kind == FilePreviewKind.TEXT -> TextPreview(
            text = preview.text.orEmpty(),
            truncated = preview.truncated,
            markdown = false,
            fileName = preview.name.ifBlank { preview.path },
            byteSize = preview.byteSize,
            wrap = wrap,
        )

        else -> PreviewNotice(
            title = stringResource(R.string.file_preview_unsupported, Format.bytes(preview.byteSize)),
            showProgress = false,
        )
    }
}

@Composable
private fun DocxDocumentPreview(document: DocxDocument?) {
    if (document == null || document.blocks.isEmpty()) {
        PreviewNotice(stringResource(R.string.file_preview_docx_failed), showProgress = false)
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
    ) {
        itemsIndexed(document.blocks, key = { index, _ -> index }) { _, block ->
            DocxBlockPreview(block = block)
        }
    }
}

@Composable
private fun DocxBlockPreview(block: DocxBlock) {
    when (block) {
        is DocxBlock.Heading -> {
            val style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall
                2 -> MaterialTheme.typography.titleLarge
                3 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall
            }
            DocxRunSequence(block.runs, style)
        }

        is DocxBlock.Paragraph -> {
            if (block.listLevel == null) {
                DocxRunSequence(block.runs, MaterialTheme.typography.bodyMedium)
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = (block.listLevel.coerceAtMost(4) * 16).dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        text = "\u2022",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.width(20.dp),
                    )
                    DocxRunSequence(
                        runs = block.runs,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        is DocxBlock.Table -> DocxTablePreview(block)
    }
}

@Composable
private fun DocxRunSequence(
    runs: List<DocxRun>,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        docxRunGroups(runs).forEach { group ->
            when (val first = group.firstOrNull()) {
                is DocxRun.Text -> SelectionContainer {
                    Text(
                        text = annotatedDocxText(group.filterIsInstance<DocxRun.Text>()),
                        style = style,
                    )
                }

                is DocxRun.Image -> DocxImagePreview(first)
                is DocxRun.UnavailableImage -> Text(
                    text = stringResource(R.string.file_preview_docx_image_unavailable),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )

                null -> Unit
            }
        }
    }
}

private fun docxRunGroups(runs: List<DocxRun>): List<List<DocxRun>> {
    val groups = mutableListOf<MutableList<DocxRun>>()
    runs.forEach { run ->
        if (run is DocxRun.Text && groups.lastOrNull()?.firstOrNull() is DocxRun.Text) {
            groups.last() += run
        } else {
            groups += mutableListOf(run)
        }
    }
    return groups
}

private fun annotatedDocxText(runs: List<DocxRun.Text>): AnnotatedString = buildAnnotatedString {
    runs.forEach { run ->
        if (run.bold || run.italic) {
            withStyle(
                SpanStyle(
                    fontWeight = if (run.bold) FontWeight.Bold else null,
                    fontStyle = if (run.italic) FontStyle.Italic else null,
                ),
            ) {
                append(run.value)
            }
        } else {
            append(run.value)
        }
    }
}

@Composable
private fun DocxImagePreview(image: DocxRun.Image) {
    var bitmap by remember(image.bytes) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(image.bytes) {
        bitmap = withContext(Dispatchers.IO) { decodeBoundedImage(image.bytes) }
    }
    val decoded = bitmap
    if (decoded == null) {
        Text(
            text = stringResource(R.string.file_preview_docx_image_unavailable),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
    } else {
        SelectionContainer {
            Image(
                bitmap = decoded.asImageBitmap(),
                contentDescription = image.altText ?: image.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm),
            )
        }
    }
}

@Composable
private fun DocxTablePreview(table: DocxBlock.Table) {
    val scroll = rememberScrollState()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm)
            .border(
                BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                Corner.sm,
            ),
    ) {
        Column {
            table.rows.forEach { row ->
                Row {
                    row.cells.forEach { cell ->
                        Column(
                            modifier = Modifier
                                .width(180.dp)
                                .heightIn(min = 48.dp)
                                .border(
                                    BorderStroke(
                                        0.5.dp,
                                        MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                )
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            cell.blocks.forEach { child -> DocxBlockPreview(child) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewFailure(failure: FilePreviewFailure, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, Corner.md)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            stringResource(failure.messageRes()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
        )
        TextButton(onClick = onRetry) {
            Icon(
                Icons.Default.Refresh,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.file_preview_retry),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun PreviewNotice(title: String, showProgress: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showProgress) CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ImagePreview(preview: FilePreviewUiState) {
    val file = preview.sourceFile
    var bitmap by remember(file?.path, file?.length()) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file?.path, file?.length()) {
        bitmap = withContext(Dispatchers.IO) {
            file?.takeIf { it.isFile }?.let(::decodeBoundedImage)
        }
    }
    if (bitmap == null) {
        PreviewNotice(stringResource(R.string.file_preview_image_failed), showProgress = false)
    } else {
        Image(
            bitmap = bitmap!!.asImageBitmap(),
            contentDescription = preview.name,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md),
        )
    }
}

private fun decodeBoundedImage(file: java.io.File): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 4_096 ||
        bounds.outHeight / sample > 4_096 ||
        (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > 12_000_000L
    ) {
        sample *= 2
    }
    return BitmapFactory.decodeFile(
        file.absolutePath,
        BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        },
    )
}

private fun decodeBoundedImage(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > 4_096 ||
        bounds.outHeight / sample > 4_096 ||
        (bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > 12_000_000L
    ) {
        sample *= 2
    }
    return BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        },
    )
}

// ── PDF: every page is a lazy row; only a small bitmap window stays in memory ──

@Composable
private fun PdfPreview(
    preview: FilePreviewUiState,
    onLoadPdfPage: (Int) -> Unit,
    onRetryPdfPage: ((Int) -> Unit)?,
) {
    val pageCount = preview.pdfPageCount
    if (pageCount <= 0) {
        PreviewNotice(stringResource(R.string.file_preview_pdf_failed), showProgress = false)
        return
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var visibleRange by remember(preview.requestId) { mutableStateOf(IntRange.EMPTY) }

    LaunchedEffect(listState, preview.requestId) {
        snapshotFlow {
            val visible = listState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty()) {
                IntRange.EMPTY
            } else {
                visible.minOf { it.index }..visible.maxOf { it.index }
            }
        }.collect { range ->
            if (range != visibleRange) visibleRange = range
        }
    }

    val needed = remember(
        preview.requestId,
        pageCount,
        visibleRange,
        preview.pdfPages.keys,
        preview.pdfLoadingPages,
        preview.pdfFailedPages,
    ) {
        val visible = if (visibleRange.isEmpty()) 0..0 else visibleRange
        FilePreviewPolicy.pdfPagesNeeded(
            visible = visible,
            pageCount = pageCount,
            loaded = preview.pdfPages.keys,
            loading = preview.pdfLoadingPages,
            failed = preview.pdfFailedPages,
        )
    }
    LaunchedEffect(needed) {
        needed.forEach(onLoadPdfPage)
    }

    val currentPage = listState.firstVisibleItemIndex.coerceIn(0, pageCount - 1)
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = {
                    scope.launch {
                        listState.animateScrollToItem((currentPage - 1).coerceAtLeast(0))
                    }
                },
                enabled = currentPage > 0,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("preview.pdf.prev"),
            ) {
                Icon(
                    Icons.Default.ChevronLeft,
                    contentDescription = stringResource(R.string.file_preview_pdf_prev),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    stringResource(R.string.file_preview_pdf_pager, currentPage + 1, pageCount),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.testTag("preview.pdf.pager"),
                )
                Text(
                    stringResource(R.string.file_preview_pdf_total, pageCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = {
                    scope.launch {
                        listState.animateScrollToItem((currentPage + 1).coerceAtMost(pageCount - 1))
                    }
                },
                enabled = currentPage < pageCount - 1,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("preview.pdf.next"),
            ) {
                Icon(
                    Icons.Default.ChevronRight,
                    contentDescription = stringResource(R.string.file_preview_pdf_next),
                )
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 12.dp),
        ) {
            items(count = pageCount, key = { it }) { index ->
                PdfPageRow(preview, index, onRetryPdfPage)
            }
        }
        Text(
            stringResource(R.string.file_preview_pdf_loaded_pages, preview.pdfPages.size, pageCount),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(top = 4.dp, bottom = 4.dp)
                .testTag("preview.pdf.loaded"),
        )
    }
}

@Composable
private fun PdfPageRow(
    preview: FilePreviewUiState,
    index: Int,
    onRetryPdfPage: ((Int) -> Unit)?,
) {
    val bitmap = preview.pdfPages[index]
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("preview.pdf.page.$index"),
    ) {
        when {
            bitmap != null -> Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.file_preview_pdf_page, index + 1),
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md),
            )

            index in preview.pdfFailedPages -> Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PreviewNotice(
                    title = stringResource(R.string.file_preview_pdf_page_failed, index + 1),
                    showProgress = false,
                )
                if (onRetryPdfPage != null) {
                    TextButton(
                        onClick = { onRetryPdfPage(index) },
                        modifier = Modifier.testTag("preview.pdf.retry.$index"),
                    ) {
                        Text(stringResource(R.string.file_preview_pdf_retry_page, index + 1))
                    }
                }
            }

            else -> Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(300.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.md),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.file_preview_pdf_page_loading, index + 1),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Text(
            stringResource(R.string.file_preview_pdf_page, index + 1),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, start = 4.dp),
        )
    }
}

// ── Source / Markdown previews with highlighting and a fixed line-number gutter ──

@Composable
private fun TextPreview(
    text: String,
    truncated: Boolean,
    markdown: Boolean,
    fileName: String,
    byteSize: Long,
    wrap: Boolean,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (markdown) {
                MarkdownFilePreview(text, wrap)
            } else {
                SourceCodePreview(text, fileName, wrap)
            }
        }
        if (truncated) {
            Text(
                stringResource(R.string.file_preview_truncated, Format.bytes(byteSize)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun SourceCodePreview(
    text: String,
    fileName: String,
    wrap: Boolean,
) {
    val language = remember(fileName) { CodeSyntaxLanguage.fromFileName(fileName) }
    val lines = remember(text, language) { SourceSyntaxHighlighter.lines(text, language) }
    val palette = codePalette()
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                language.displayName.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.5.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.file_preview_line_count, lines.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        CodeSurface(
            lines = lines,
            palette = palette,
            wrap = wrap,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun MarkdownFilePreview(text: String, wrap: Boolean) {
    val blocks = remember(text) { MarkdownBlocks.parse(text) }
    val palette = codePalette()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(Space.sm + 2.dp),
    ) {
        if (blocks.isEmpty()) {
            Text(
                text.ifEmpty { " " },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        blocks.forEach { block ->
            PreviewMarkdownBlock(block, wrap, palette)
        }
    }
}

@Composable
private fun PreviewMarkdownBlock(
    block: MarkdownBlock,
    wrap: Boolean,
    palette: CodePalette,
) {
    val color = MaterialTheme.colorScheme.onSurface
    val codeColor = MaterialTheme.colorScheme.onSurface
    val linkColor = MaterialTheme.colorScheme.primary
    when (block) {
        is MarkdownBlock.Paragraph -> SelectionContainer {
            Text(
                text = inlineMarkdown(block.text, codeColor, linkColor),
                style = MaterialTheme.typography.bodyMedium,
                color = color,
            )
        }

        is MarkdownBlock.Heading -> {
            val style = when (block.level) {
                1 -> MaterialTheme.typography.titleLarge
                2 -> MaterialTheme.typography.titleMedium
                3, 4 -> MaterialTheme.typography.bodyLarge
                else -> MaterialTheme.typography.bodyMedium
            }
            SelectionContainer {
                Text(
                    text = inlineMarkdown(block.text, codeColor, linkColor),
                    style = style.copy(fontWeight = FontWeight.SemiBold),
                    color = color,
                    modifier = Modifier.padding(top = if (block.level <= 2) 4.dp else 2.dp),
                )
            }
        }

        is MarkdownBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (item in block.items) {
                Row(modifier = Modifier.padding(start = (item.indent * 6).dp)) {
                    Text(
                        text = item.marker,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        modifier = Modifier.widthIn(min = 18.dp),
                    )
                    Spacer(Modifier.width(Space.sm))
                    SelectionContainer(modifier = Modifier.weight(1f)) {
                        Text(
                            text = inlineMarkdown(item.text, codeColor, linkColor),
                            style = MaterialTheme.typography.bodyMedium,
                            color = color,
                        )
                    }
                }
            }
        }

        is MarkdownBlock.Quote -> Row(modifier = Modifier.height(IntrinsicSize.Min)) {
            Box(
                Modifier
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)),
            )
            SelectionContainer {
                Text(
                    text = inlineMarkdown(block.text, codeColor, linkColor),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
        }

        is MarkdownBlock.Code -> PreviewMarkdownCodeBlock(block, wrap, palette)

        is MarkdownBlock.Table -> PreviewMarkdownTable(block, color, codeColor, linkColor)

        is MarkdownBlock.Image -> ConversationImageBlock(
            target = ConversationImageTarget(path = block.path, alt = block.alt),
        )

        MarkdownBlock.Divider -> Box(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .height(0.5.dp)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)),
        )
    }
}

@Composable
private fun PreviewMarkdownCodeBlock(
    block: MarkdownBlock.Code,
    wrap: Boolean,
    palette: CodePalette,
) {
    val clipboard = LocalClipboardManager.current
    val language = remember(block.language) { CodeSyntaxLanguage.fromHint(block.language) }
    val lines = remember(block.text, language) { SourceSyntaxHighlighter.lines(block.text, language) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f), Corner.sm)
            .border(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), Corner.sm)
            .padding(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!block.language.isNullOrBlank()) {
                Text(
                    text = block.language.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.5.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                IconButton(
                    onClick = { clipboard.setText(AnnotatedString(block.text)) },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(
                        Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.copy_code),
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        CodeSurface(
            lines = lines,
            palette = palette,
            wrap = wrap,
            modifier = Modifier.fillMaxWidth(),
            scrollable = false,
        )
    }
}

@Composable
private fun PreviewMarkdownTable(
    table: MarkdownBlock.Table,
    color: Color,
    codeColor: Color,
    linkColor: Color,
) {
    val lineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Corner.sm)
            .border(0.5.dp, lineColor, Corner.sm)
            .horizontalScroll(rememberScrollState()),
    ) {
        Column {
            PreviewMarkdownTableRow(table.header, table.align, header = true, zebra = false, color, codeColor, linkColor)
            table.rows.forEachIndexed { index, row ->
                PreviewMarkdownTableRow(row, table.align, header = false, zebra = index % 2 == 1, color, codeColor, linkColor)
            }
        }
    }
}

@Composable
private fun PreviewMarkdownTableRow(
    cells: List<String>,
    align: List<CellAlign>,
    header: Boolean,
    zebra: Boolean,
    color: Color,
    codeColor: Color,
    linkColor: Color,
) {
    val fill = when {
        header -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
        zebra -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.03f)
        else -> Color.Transparent
    }
    val cellWidth = 160.dp
    Row(modifier = Modifier.background(fill)) {
        cells.forEachIndexed { index, cell ->
            val textAlign = when (align.getOrNull(index)) {
                CellAlign.CENTER -> TextAlign.Center
                CellAlign.END -> TextAlign.End
                else -> TextAlign.Start
            }
            Text(
                text = inlineMarkdown(cell, codeColor, linkColor),
                style = if (header) {
                    MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                } else {
                    MaterialTheme.typography.bodySmall
                },
                color = color,
                textAlign = textAlign,
                modifier = Modifier
                    .width(cellWidth)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

// ── Code rendering ───────────────────────────────────────────────────────────

private data class CodePalette(
    val keyword: Color,
    val type: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val function: Color,
    val property: Color,
    val attribute: Color,
    val tag: Color,
    val heading: Color,
) {
    fun colorOf(kind: CodeTokenKind): Color = when (kind) {
        CodeTokenKind.KEYWORD -> keyword
        CodeTokenKind.TYPE -> type
        CodeTokenKind.STRING -> string
        CodeTokenKind.COMMENT -> comment
        CodeTokenKind.NUMBER -> number
        CodeTokenKind.FUNCTION -> function
        CodeTokenKind.PROPERTY -> property
        CodeTokenKind.ATTRIBUTE -> attribute
        CodeTokenKind.TAG -> tag
        CodeTokenKind.HEADING -> heading
    }
}

@Composable
private fun codePalette(): CodePalette {
    val dark = LocalMizarDark.current
    return remember(dark) {
        if (dark) {
            CodePalette(
                keyword = Color(0xFFC4B5FD),
                type = Color(0xFF67E8F9),
                string = Color(0xFF86EFAC),
                comment = Color(0xFF9CA3AF),
                number = Color(0xFFFCD34D),
                function = Color(0xFF93C5FD),
                property = Color(0xFF7DD3FC),
                attribute = Color(0xFFE9D5FF),
                tag = Color(0xFFF9A8D4),
                heading = Color(0xFF5EEAD4),
            )
        } else {
            CodePalette(
                keyword = Color(0xFF7C3AED),
                type = Color(0xFF0E7490),
                string = Color(0xFF15803D),
                comment = Color(0xFF6B7280),
                number = Color(0xFFB45309),
                function = Color(0xFF2563EB),
                property = Color(0xFF0369A1),
                attribute = Color(0xFF9333EA),
                tag = Color(0xFFBE185D),
                heading = Color(0xFF0F766E),
            )
        }
    }
}

private fun CodeLine.toAnnotated(palette: CodePalette): AnnotatedString = buildAnnotatedString {
    append(text)
    tokens.forEach { span ->
        val start = span.start.coerceAtLeast(0)
        val end = span.end.coerceAtMost(text.length)
        if (end > start) {
            addStyle(SpanStyle(color = palette.colorOf(span.kind)), start, end)
        }
    }
}

@Composable
private fun CodeSurface(
    lines: List<CodeLine>,
    palette: CodePalette,
    wrap: Boolean,
    modifier: Modifier = Modifier,
    scrollable: Boolean = true,
) {
    val style = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        lineHeight = 18.sp,
        color = MaterialTheme.colorScheme.onSurface,
        fontFeatureSettings = "tnum",
    )
    val gutterStyle = style.copy(
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
    )
    val gutterWidth = with(LocalDensity.current) {
        val digits = lines.size.coerceAtLeast(1).toString().length
        (8 * digits + 18).dp
    }
    if (lines.isEmpty()) {
        Box(
            modifier = modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm)
                .padding(12.dp),
        ) {
            Text(" ", style = style)
        }
        return
    }
    val annotated = remember(lines, palette) { lines.map { it.toAnnotated(palette) } }
    val gutterText = remember(lines.size) { (1..lines.size).joinToString("\n") }

    if (!wrap) {
        val vertical = rememberScrollState()
        val horizontal = rememberScrollState()
        Row(
            modifier = modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm)
                .then(if (scrollable) Modifier.verticalScroll(vertical) else Modifier)
                .padding(vertical = 10.dp),
        ) {
            Text(
                gutterText,
                style = gutterStyle,
                textAlign = TextAlign.End,
                softWrap = false,
                modifier = Modifier
                    .width(gutterWidth)
                    .padding(start = 8.dp, end = 8.dp)
                    .testTag("preview.code.gutter"),
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(horizontal),
            ) {
                SelectionContainer {
                    Text(
                        text = buildAnnotatedCode(annotated),
                        style = style,
                        softWrap = false,
                        modifier = Modifier.padding(end = 14.dp),
                    )
                }
            }
        }
    } else {
        val vertical = rememberScrollState()
        Column(
            modifier = modifier
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, Corner.sm)
                .then(if (scrollable) Modifier.verticalScroll(vertical) else Modifier)
                .padding(vertical = 10.dp),
        ) {
            lines.forEachIndexed { index, _ ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        (index + 1).toString(),
                        style = gutterStyle,
                        textAlign = TextAlign.End,
                        modifier = Modifier
                            .width(gutterWidth)
                            .padding(start = 8.dp, end = 8.dp),
                    )
                    SelectionContainer(modifier = Modifier.weight(1f)) {
                        Text(
                            text = annotated[index],
                            style = style,
                            modifier = Modifier.padding(end = 14.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun buildAnnotatedCode(lines: List<AnnotatedString>): AnnotatedString = buildAnnotatedString {
    lines.forEachIndexed { index, line ->
        if (index > 0) append("\n")
        append(line)
    }
}

private fun FilePreviewFailure.messageRes(): Int = when (this) {
    FilePreviewFailure.READ -> R.string.file_preview_failed
    FilePreviewFailure.TOO_LARGE -> R.string.file_preview_too_large
    FilePreviewFailure.CACHE -> R.string.file_preview_cache_failed
    FilePreviewFailure.PDF -> R.string.file_preview_pdf_failed
    FilePreviewFailure.DOCX -> R.string.file_preview_docx_failed
    FilePreviewFailure.SHARE -> R.string.file_preview_share_failed
}
