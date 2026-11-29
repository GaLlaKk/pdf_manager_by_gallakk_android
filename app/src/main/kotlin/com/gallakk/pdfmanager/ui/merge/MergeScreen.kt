package com.gallakk.pdfmanager.ui.merge

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.gallakk.pdfmanager.R
import com.gallakk.pdfmanager.ui.OperationPanel
import com.gallakk.pdfmanager.ui.OperationState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun MergeScreen(modifier: Modifier = Modifier, viewModel: MergeViewModel = viewModel()) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val selectedItemId by viewModel.selectedItemId.collectAsStateWithLifecycle()
    val previewPage by viewModel.previewPage.collectAsStateWithLifecycle()
    val rotations by viewModel.rotations.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val selectedItem = items.firstOrNull { it.id == selectedItemId }
    val selectedRotations = selectedItem?.let { rotations[it.id].orEmpty() }.orEmpty()
    val selectedPageRotation = selectedRotations[previewPage] ?: 0

    val pickPdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.addUris(uris)
    }
    val createOutput = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) viewModel.merge(uri)
    }
    val saveRotatedCopy = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) viewModel.saveRotatedCopy(uri)
    }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.merge_title), style = MaterialTheme.typography.titleMedium)
        Button(onClick = { pickPdfs.launch(arrayOf("application/pdf")) }) { Text(stringResource(R.string.open_pdf)) }

        if (items.isEmpty()) {
            Text(stringResource(R.string.no_selection))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                val selected = item.id == selectedItemId
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                        .clickable { viewModel.select(index) }
                        .padding(8.dp),
                ) {
                    Text("${index + 1}. ${item.name}")
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { viewModel.move(index, -1) }, enabled = index > 0) {
                            Text(stringResource(R.string.move_up))
                        }
                        TextButton(onClick = { viewModel.move(index, 1) }, enabled = index < items.lastIndex) {
                            Text(stringResource(R.string.move_down))
                        }
                        TextButton(onClick = { viewModel.remove(index) }) { Text(stringResource(R.string.remove_selection)) }
                    }
                }
            }
        }

        PreviewPanel(
            file = selectedItem?.file,
            pageIndex = previewPage,
            pageRotation = selectedPageRotation,
            onPreviousPage = { pageCount -> viewModel.setPreviewPage(previewPage - 1, pageCount) },
            onNextPage = { pageCount -> viewModel.setPreviewPage(previewPage + 1, pageCount) },
            onRotateLeft = { pageCount -> viewModel.rotateCurrentPage(270, pageCount) },
            onRotateRight = { pageCount -> viewModel.rotateCurrentPage(90, pageCount) },
            enabled = state !is OperationState.Running,
        )

        Button(
            onClick = {
                val selectedName = selectedItem?.name ?: stringResource(R.string.filename_default_document)
                saveRotatedCopy.launch("${selectedName.substringBeforeLast('.')}_rotated.pdf")
            },
            enabled = viewModel.hasRotationsForSelected() && state !is OperationState.Running,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.save_rotated)) }

        OperationPanel(state, onCancel = viewModel::cancel, onDismiss = viewModel::dismiss)
        Button(
            onClick = { createOutput.launch(stringResource(R.string.filename_merged_pdf)) },
            enabled = items.isNotEmpty() && state !is OperationState.Running,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.merge)) }
    }
}

@Composable
private fun PreviewPanel(
    file: File?,
    pageIndex: Int,
    pageRotation: Int,
    onPreviousPage: (Int) -> Unit,
    onNextPage: (Int) -> Unit,
    onRotateLeft: (Int) -> Unit,
    onRotateRight: (Int) -> Unit,
    enabled: Boolean,
) {
    if (file == null) {
        Text(stringResource(R.string.no_pdf_selected_preview))
        return
    }
    val rendererState = rememberPdfRenderer(file)
    DisposableEffect(rendererState) {
        onDispose { rendererState.close() }
    }
    val pageCount = rendererState.renderer?.pageCount ?: 0
    val safePage = pageIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    val pageBitmap by produceState<Bitmap?>(initialValue = null, key1 = rendererState.renderer, key2 = safePage) {
        value = withContext(Dispatchers.Default) {
            val renderer = rendererState.renderer ?: return@withContext null
            if (safePage !in 0 until renderer.pageCount) return@withContext null
            renderer.openPage(safePage).use { page ->
                val maxSize = 1280f
                val scale = minOf(maxSize / page.width, maxSize / page.height, 1f)
                val width = (page.width * scale).toInt().coerceAtLeast(1)
                val height = (page.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    Text(stringResource(R.string.preview_title), style = MaterialTheme.typography.titleSmall)
    when {
        rendererState.error != null -> Text(stringResource(R.string.preview_unavailable, rendererState.error))
        pageBitmap == null -> Text(stringResource(R.string.preview_not_available, file.name))
        else -> Image(
            bitmap = pageBitmap!!.asImageBitmap(),
            contentDescription = stringResource(R.string.preview_title),
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(pageBitmap!!.width.toFloat() / pageBitmap!!.height.toFloat())
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small)
                .rotate(pageRotation.toFloat()),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = { onPreviousPage(pageCount) },
            enabled = enabled && pageCount > 0 && safePage > 0,
        ) { Text(stringResource(R.string.preview_previous_page)) }
        Text(
            if (pageCount > 0) stringResource(R.string.page_label, safePage + 1, pageCount) else stringResource(R.string.preview_not_available, file.name),
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(
            onClick = { onNextPage(pageCount) },
            enabled = enabled && pageCount > 0 && safePage < pageCount - 1,
        ) { Text(stringResource(R.string.preview_next_page)) }
        TextButton(onClick = { onRotateLeft(pageCount) }, enabled = enabled && pageCount > 0) {
            Text(stringResource(R.string.rotate_left))
        }
        TextButton(onClick = { onRotateRight(pageCount) }, enabled = enabled && pageCount > 0) {
            Text(stringResource(R.string.rotate_right))
        }
    }
}

@Composable
private fun rememberPdfRenderer(file: File): RendererState {
    return remember(file.absolutePath) {
        runCatching {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(descriptor)
            RendererState(renderer = renderer, descriptor = descriptor)
        }.getOrElse { RendererState(error = it.message ?: it.toString()) }
    }
}

private data class RendererState(
    val renderer: PdfRenderer? = null,
    val descriptor: ParcelFileDescriptor? = null,
    val error: String? = null,
) {
    fun close() {
        runCatching { renderer?.close() }
        runCatching { descriptor?.close() }
    }
}
