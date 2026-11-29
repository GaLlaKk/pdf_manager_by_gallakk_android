package com.gallakk.pdfmanager.ui.merge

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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PdfItem(val id: Long, val name: String, val file: File)

class MergeViewModel(application: Application) : OperationViewModel(application) {
    private val _items = MutableStateFlow<List<PdfItem>>(emptyList())
    val items: StateFlow<List<PdfItem>> = _items.asStateFlow()
    private val _selectedItemId = MutableStateFlow<Long?>(null)
    val selectedItemId: StateFlow<Long?> = _selectedItemId.asStateFlow()
    private val _previewPage = MutableStateFlow(0)
    val previewPage: StateFlow<Int> = _previewPage.asStateFlow()
    private val _rotations = MutableStateFlow<Map<Long, Map<Int, Int>>>(emptyMap())
    val rotations: StateFlow<Map<Long, Map<Int, Int>>> = _rotations.asStateFlow()
    private var nextId = 0L

    fun addUris(uris: List<Uri>) {
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    runCatching {
                        val file = UriFiles.copyToCache(context, uri, workDir)
                        PdfItem(nextId++, UriFiles.displayName(context, uri), file)
                    }.getOrNull()
                }
            }
            _items.update { it + added }
            if (added.isNotEmpty() && _selectedItemId.value == null) _selectedItemId.value = added.first().id
            if (added.size < uris.size) showMessage(UiText(R.string.invalid_pdf), UiText(R.string.not_a_pdf))
        }
    }

    fun remove(index: Int) {
        var removed: PdfItem? = null
        _items.update { list ->
            if (index !in list.indices) return@update list
            removed = list[index]
            list.filterIndexed { i, _ -> i != index }
        }
        val removedItem = removed ?: return
        _rotations.update { it - removedItem.id }
        if (_selectedItemId.value == removedItem.id) {
            val next = _items.value.getOrNull(index)?.id ?: _items.value.lastOrNull()?.id
            _selectedItemId.value = next
            _previewPage.value = 0
        }
    }

    fun move(index: Int, delta: Int) = _items.update { list ->
        val target = index + delta
        if (index !in list.indices || target !in list.indices) return@update list
        list.toMutableList().apply { add(target, removeAt(index)) }
    }

    fun select(index: Int) {
        val item = _items.value.getOrNull(index) ?: return
        if (_selectedItemId.value != item.id) {
            _selectedItemId.value = item.id
            _previewPage.value = 0
        }
    }

    fun setPreviewPage(pageIndex: Int, pageCount: Int) {
        if (pageCount <= 0) return
        _previewPage.value = pageIndex.coerceIn(0, pageCount - 1)
    }

    fun rotateCurrentPage(delta: Int, pageCount: Int) {
        val selectedId = _selectedItemId.value ?: return
        val page = _previewPage.value
        if (pageCount <= 0 || page !in 0 until pageCount) return
        _rotations.update { all ->
            val current = all[selectedId].orEmpty().toMutableMap()
            val before = current[page] ?: 0
            val after = (before + delta).mod(360)
            if (after == 0) {
                current.remove(page)
            } else {
                current[page] = after
            }
            if (current.isEmpty()) all - selectedId else all + (selectedId to current)
        }
    }

    fun hasRotationsForSelected(): Boolean {
        val selectedId = _selectedItemId.value ?: return false
        return !_rotations.value[selectedId].isNullOrEmpty()
    }

    fun selectedItem(): PdfItem? {
        val selectedId = _selectedItemId.value ?: return null
        return _items.value.firstOrNull { it.id == selectedId }
    }

    fun merge(output: Uri) {
        val orderedItems = _items.value
        val files = orderedItems.map { it.file }
        if (files.isEmpty()) {
            showMessage(UiText(R.string.app_error), UiText(R.string.select_pdf_to_merge))
            return
        }
        val rotationsByFile = orderedItems.associateNotNull { item ->
            _rotations.value[item.id].takeUnless { it.isNullOrEmpty() }?.let { item.file to it }
        }
        launchOperation(failure = { UiText(R.string.merge_fail, listOf(it)) }) { progress ->
            val temporary = File(workDir, "merged-${System.nanoTime()}.pdf")
            try {
                PdfManagerService.mergePdfs(files, temporary, pageRotations = rotationsByFile, onProgress = progress)
                UriFiles.copyFileToUri(context, temporary, output)
            } finally {
                temporary.delete()
            }
            UiText(R.string.success_merge) to UiText(R.string.merge_success_details, listOf(UriFiles.displayName(context, output)))
        }
    }

    fun saveRotatedCopy(output: Uri) {
        val selected = selectedItem() ?: return
        val pageRotations = _rotations.value[selected.id].orEmpty()
        if (pageRotations.isEmpty()) return
        launchOperation(failure = { UiText(R.string.rotated_fail, listOf(it)) }) {
            val temporary = File(workDir, "rotated-${System.nanoTime()}.pdf")
            try {
                PdfManagerService.rotatePdfPages(selected.file, temporary, pageRotations)
                UriFiles.copyFileToUri(context, temporary, output)
            } finally {
                temporary.delete()
            }
            UiText(R.string.rotated_success) to UiText(
                R.string.rotated_success_details,
                listOf(UriFiles.displayName(context, output)),
            )
        }
    }

    private inline fun <T, K, V> Iterable<T>.associateNotNull(transform: (T) -> Pair<K, V>?): Map<K, V> {
        val destination = LinkedHashMap<K, V>()
        for (element in this) {
            val pair = transform(element) ?: continue
            destination[pair.first] = pair.second
        }
        return destination
    }
}
