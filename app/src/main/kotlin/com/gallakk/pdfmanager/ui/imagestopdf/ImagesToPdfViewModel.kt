package com.gallakk.pdfmanager.ui.imagestopdf

import android.app.Application
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.gallakk.pdfmanager.R
import com.gallakk.pdfmanager.files.UriFiles
import com.gallakk.pdfmanager.pdf.ImagePageFormat
import com.gallakk.pdfmanager.pdf.ImagePageOrientation
import com.gallakk.pdfmanager.pdf.PdfManagerService
import com.gallakk.pdfmanager.ui.OperationViewModel
import com.gallakk.pdfmanager.ui.UiText
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ImageItem(val id: Long, val name: String, val file: File)

class ImagesToPdfViewModel(application: Application) : OperationViewModel(application) {
    private val _items = MutableStateFlow<List<ImageItem>>(emptyList())
    val items: StateFlow<List<ImageItem>> = _items.asStateFlow()
    private val _format = MutableStateFlow(ImagePageFormat.A4)
    val format: StateFlow<ImagePageFormat> = _format.asStateFlow()
    private val _orientation = MutableStateFlow(ImagePageOrientation.AUTO)
    val orientation: StateFlow<ImagePageOrientation> = _orientation.asStateFlow()
    private var nextId = 0L

    fun addUris(uris: List<Uri>) {
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching {
                        val file = UriFiles.copyToCache(context, uri, workDir, enforcePdfExtension = false)
                        require(PdfManagerService.isSupportedImageFile(file)) { "Unsupported image format." }
                        ImageItem(nextId++, UriFiles.displayName(context, uri), file)
                    }.getOrNull()
                }
            }
            _items.update { it + added }
            if (added.size < uris.size) showMessage(UiText(R.string.app_error), UiText(R.string.images_to_pdf_invalid_image))
        }
    }

    fun remove(index: Int) = _items.update { list -> list.filterIndexed { i, _ -> i != index } }

    fun move(index: Int, delta: Int) = _items.update { list ->
        val target = index + delta
        if (index !in list.indices || target !in list.indices) return@update list
        list.toMutableList().apply { add(target, removeAt(index)) }
    }

    fun setFormat(format: ImagePageFormat) {
        _format.value = format
    }

    fun setOrientation(orientation: ImagePageOrientation) {
        _orientation.value = orientation
    }

    fun createPdf(output: Uri) {
        val imageFiles = _items.value.map { it.file }
        if (imageFiles.isEmpty()) {
            showMessage(UiText(R.string.app_error), UiText(R.string.images_to_pdf_select_images))
            return
        }
        val format = _format.value
        val orientation = _orientation.value
        launchOperation(failure = { UiText(R.string.images_to_pdf_fail, listOf(it)) }) { progress ->
            val temporary = File(workDir, "images-pdf-${System.nanoTime()}.pdf")
            try {
                PdfManagerService.imagesToPdf(imageFiles, temporary, format, orientation, onProgress = progress)
                UriFiles.copyFileToUri(context, temporary, output)
            } finally {
                temporary.delete()
            }
            UiText(R.string.images_to_pdf_success) to UiText(
                R.string.images_to_pdf_success_details,
                listOf(UriFiles.displayName(context, output)),
            )
        }
    }
}

