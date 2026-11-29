package com.gallakk.pdfmanager.ui.exportimages

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.gallakk.pdfmanager.R
import com.gallakk.pdfmanager.files.UriFiles
import com.gallakk.pdfmanager.pdf.PdfManagerService
import com.gallakk.pdfmanager.ui.OperationViewModel
import com.gallakk.pdfmanager.ui.UiText
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ExportImagesViewModel(application: Application) : OperationViewModel(application) {
    private val _input = MutableStateFlow<Pair<String, File>?>(null)
    val input: StateFlow<Pair<String, File>?> = _input.asStateFlow()

    fun selectPdf(uri: Uri) {
        viewModelScope.launch {
            val picked = withContext(Dispatchers.IO) {
                runCatching { UriFiles.displayName(context, uri) to UriFiles.copyToCache(context, uri, workDir) }.getOrNull()
            }
            if (picked == null) showMessage(UiText(R.string.invalid_pdf), UiText(R.string.not_a_pdf)) else _input.value = picked
        }
    }

    fun exportTo(treeUri: Uri) {
        val (_, file) = _input.value ?: run {
            showMessage(UiText(R.string.app_error), UiText(R.string.export_images_select_pdf))
            return
        }
        launchOperation(failure = { UiText(R.string.export_images_fail, listOf(it)) }) { progress ->
            val staging = File(workDir, "images-${System.nanoTime()}").apply { mkdirs() }
            try {
                val images = PdfManagerService.exportPdfPagesAsImages(file, staging) { current, total ->
                    progress(current, total * 2)
                }
                images.forEachIndexed { index, image ->
                    UriFiles.copyFileToTree(context, image, treeUri, image.name)
                    progress(images.size + index + 1, images.size * 2)
                }
                UiText(R.string.export_images_success) to UiText(R.string.export_images_success_details, listOf(images.size))
            } finally {
                staging.deleteRecursively()
            }
        }
    }
}

