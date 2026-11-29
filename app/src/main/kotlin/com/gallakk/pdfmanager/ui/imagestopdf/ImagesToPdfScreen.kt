package com.gallakk.pdfmanager.ui.imagestopdf

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.gallakk.pdfmanager.R
import com.gallakk.pdfmanager.pdf.ImagePageFormat
import com.gallakk.pdfmanager.pdf.ImagePageOrientation
import com.gallakk.pdfmanager.ui.OperationPanel
import com.gallakk.pdfmanager.ui.OperationState

private val imageMimeTypes = arrayOf(
    "image/jpeg",
    "image/png",
    "image/bmp",
    "image/webp",
    "image/tiff",
)

@Composable
fun ImagesToPdfScreen(modifier: Modifier = Modifier, viewModel: ImagesToPdfViewModel = viewModel()) {
    val items by viewModel.items.collectAsStateWithLifecycle()
    val format by viewModel.format.collectAsStateWithLifecycle()
    val orientation by viewModel.orientation.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()

    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) viewModel.addUris(uris)
    }
    val createOutput = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) viewModel.createPdf(uri)
    }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.images_to_pdf_title), style = MaterialTheme.typography.titleMedium)
        Button(onClick = { pickImages.launch(imageMimeTypes) }) { Text(stringResource(R.string.images_to_pdf_choose_images)) }
        if (items.isEmpty()) {
            Text(stringResource(R.string.images_to_pdf_no_selection))
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                Column(Modifier.fillMaxWidth()) {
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

        Text(stringResource(R.string.images_to_pdf_page_format_label))
        OptionRow(
            selected = format == ImagePageFormat.A4,
            label = stringResource(R.string.images_to_pdf_format_a4),
            onClick = { viewModel.setFormat(ImagePageFormat.A4) },
        )
        OptionRow(
            selected = format == ImagePageFormat.A3,
            label = stringResource(R.string.images_to_pdf_format_a3),
            onClick = { viewModel.setFormat(ImagePageFormat.A3) },
        )

        Text(stringResource(R.string.images_to_pdf_orientation_label))
        OptionRow(
            selected = orientation == ImagePageOrientation.PORTRAIT,
            label = stringResource(R.string.images_to_pdf_orientation_portrait),
            onClick = { viewModel.setOrientation(ImagePageOrientation.PORTRAIT) },
        )
        OptionRow(
            selected = orientation == ImagePageOrientation.LANDSCAPE,
            label = stringResource(R.string.images_to_pdf_orientation_landscape),
            onClick = { viewModel.setOrientation(ImagePageOrientation.LANDSCAPE) },
        )
        OptionRow(
            selected = orientation == ImagePageOrientation.AUTO,
            label = stringResource(R.string.images_to_pdf_orientation_auto),
            onClick = { viewModel.setOrientation(ImagePageOrientation.AUTO) },
        )

        OperationPanel(state, onCancel = viewModel::cancel, onDismiss = viewModel::dismiss)
        Button(
            onClick = { createOutput.launch(stringResource(R.string.filename_images_pdf)) },
            enabled = items.isNotEmpty() && state !is OperationState.Running,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.images_to_pdf_button)) }
    }
}

@Composable
private fun OptionRow(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

