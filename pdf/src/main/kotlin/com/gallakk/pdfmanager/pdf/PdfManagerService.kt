package com.gallakk.pdfmanager.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.min

/** Rotations temporaires : fichier -> (index de page 0-based -> delta en degrés). */
typealias PageRotations = Map<File, Map<Int, Int>>

/** Progression : (étape courante, total d'étapes). */
typealias ProgressListener = (current: Int, total: Int) -> Unit

private val VALID_ROTATIONS = setOf(0, 90, 180, 270)
private val SUPPORTED_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "bmp", "tif", "tiff", "webp")

enum class ImagePageFormat {
    A4,
    A3,
}

enum class ImagePageOrientation {
    PORTRAIT,
    LANDSCAPE,
    AUTO,
}

/** Équivalent de `pdf_manager_service.py` ; sans dépendance à l'UI Android. */
object PdfManagerService {

    fun isPdfFile(file: File): Boolean =
        file.name.lowercase().endsWith(".pdf") && file.isFile

    fun isSupportedImageFile(file: File): Boolean {
        val extension = file.extension.lowercase()
        return file.isFile && extension in SUPPORTED_IMAGE_EXTENSIONS
    }

    fun formatPageNumber(pageNumber: Int, totalPages: Int): String {
        if (totalPages <= 0) return pageNumber.toString()
        return pageNumber.toString().padStart(totalPages.toString().length, '0')
    }

    /** Fusionne [pdfFiles] dans l'ordre de la liste en appliquant [pageRotations]. */
    suspend fun mergePdfs(
        pdfFiles: List<File>,
        output: File,
        pageRotations: PageRotations = emptyMap(),
        onProgress: ProgressListener = { _, _ -> },
    ) {
        require(pdfFiles.isNotEmpty()) { "Aucun fichier PDF sélectionné." }
        val destination = output.absoluteFile
        // Les sources doivent rester ouvertes jusqu'à l'enregistrement.
        val sources = mutableListOf<PDDocument>()
        try {
            writeAtomically(destination, ".pdf-merge-") { temporary ->
                PDDocument(memorySetting()).use { merged ->
                    pdfFiles.forEachIndexed { index, file ->
                        coroutineContext.ensureActive()
                        if (!file.isFile) throw FileNotFoundException("Fichier introuvable : $file")
                        val source = PDDocument.load(file, memorySetting())
                        sources += source
                        val firstPageIndex = merged.numberOfPages
                        for (page in source.pages) merged.importPage(page)
                        applyPageRotations(merged, firstPageIndex, pageRotations[file].orEmpty())
                        onProgress(index + 1, pdfFiles.size)
                    }
                    coroutineContext.ensureActive()
                    merged.save(temporary)
                }
            }
        } finally {
            sources.forEach { runCatching { it.close() } }
        }
    }

    /** Découpe [pdfFile] en `{nom}_{n}.pdf` (n rempli de zéros) dans [outputDir]. */
    suspend fun splitPdfPages(
        pdfFile: File,
        outputDir: File? = null,
        onProgress: ProgressListener = { _, _ -> },
    ): List<File> {
        require(isPdfFile(pdfFile)) { "Le fichier PDF est introuvable ou invalide : $pdfFile" }
        val input = pdfFile.absoluteFile
        val destinationDir = (outputDir ?: input.parentFile!!).absoluteFile
        destinationDir.mkdirs()

        val created = mutableListOf<File>()
        try {
            PDDocument.load(input, memorySetting()).use { source ->
                val total = source.numberOfPages
                require(total > 0) { "Le PDF est vide : $input" }
                val baseName = input.nameWithoutExtension
                source.pages.forEachIndexed { index, page ->
                    coroutineContext.ensureActive()
                    val target = File(destinationDir, "${baseName}_${formatPageNumber(index + 1, total)}.pdf")
                    writeAtomically(target, ".pdf-split-") { temporary ->
                        PDDocument(memorySetting()).use { single ->
                            single.importPage(page)
                            single.save(temporary)
                        }
                    }
                    created += target
                    onProgress(index + 1, total)
                }
            }
        } catch (e: Throwable) {
            // Pas de résultat partiel en cas d'échec ou d'annulation.
            created.forEach { it.delete() }
            throw e
        }
        return created
    }

    /** Enregistre une copie pivotée de [pdfFile] sans modifier la source. */
    suspend fun rotatePdfPages(
        pdfFile: File,
        output: File,
        pageRotations: Map<Int, Int>,
    ): File {
        require(isPdfFile(pdfFile)) { "The PDF file is missing or invalid: $pdfFile" }
        val destination = validateOutput(pdfFile, output)
        writeAtomically(destination, ".pdf-rotate-") { temporary ->
            PDDocument.load(pdfFile, memorySetting()).use { document ->
                applyPageRotations(document, 0, pageRotations)
                coroutineContext.ensureActive()
                document.save(temporary)
            }
        }
        return destination
    }

    /** Compresse [pdfFile] vers [output] (distinct de la source) selon [mode]. */
    suspend fun compressPdf(
        pdfFile: File,
        output: File,
        mode: CompressionMode = CompressionMode.LOSSLESS,
        onProgress: ProgressListener = { _, _ -> },
    ): CompressionResult = withContext(Dispatchers.IO) {
        require(isPdfFile(pdfFile)) { "The PDF file is missing or invalid: $pdfFile" }
        val destination = validateOutput(pdfFile, output)
        writeAtomically(destination, ".pdf-compress-") { temporary ->
            PDDocument.load(pdfFile, memorySetting()).use { document ->
                val pages = document.pages.toList()
                val total = pages.size
                val scanner = if (mode == CompressionMode.BALANCED) {
                    ImageDpiScanner().also { dpiScanner -> pages.forEach(dpiScanner::processPage) }
                } else {
                    null
                }
                val replaced = HashMap<COSStream, PDImageXObject?>()
                val visitedForms = HashSet<COSStream>()
                pages.forEachIndexed { index, page ->
                    coroutineContext.ensureActive()
                    deflateContentStreams(page.cosObject.getDictionaryObject(COSName.CONTENTS))
                    if (scanner != null) {
                        recompressImages(document, page, scanner, replaced, visitedForms)
                    }
                    onProgress(index + 1, total)
                }
                coroutineContext.ensureActive()
                document.save(temporary)
                coroutineContext.ensureActive()
            }
        }
        CompressionResult(destination, pdfFile.length(), destination.length())
    }

    /** Exporte chaque page de [pdfFile] vers une image PNG dans [outputDir]. */
    suspend fun exportPdfPagesAsImages(
        pdfFile: File,
        outputDir: File,
        onProgress: ProgressListener = { _, _ -> },
    ): List<File> = withContext(Dispatchers.IO) {
        require(isPdfFile(pdfFile)) { "The PDF file is missing or invalid: $pdfFile" }
        val input = pdfFile.absoluteFile
        val destinationDir = outputDir.absoluteFile.apply { mkdirs() }
        val created = mutableListOf<File>()
        var descriptor: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            descriptor = ParcelFileDescriptor.open(input, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor)
            val total = renderer.pageCount
            require(total > 0) { "The PDF is empty: $input" }
            val baseName = input.nameWithoutExtension
            for (index in 0 until total) {
                coroutineContext.ensureActive()
                val target = File(destinationDir, "${baseName}_${formatPageNumber(index + 1, total)}.png")
                renderer.openPage(index).use { page ->
                    val maxDimension = 2048f
                    val scale = min(maxDimension / page.width, maxDimension / page.height).coerceAtMost(2f).coerceAtLeast(1f)
                    val width = (page.width * scale).toInt().coerceAtLeast(1)
                    val height = (page.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        target.outputStream().use { stream ->
                            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                                "Failed to export page ${index + 1} as PNG."
                            }
                        }
                    } finally {
                        bitmap.recycle()
                    }
                }
                created += target
                onProgress(index + 1, total)
            }
        } catch (e: Throwable) {
            created.forEach { it.delete() }
            throw e
        } finally {
            runCatching { renderer?.close() }
            runCatching { descriptor?.close() }
        }
        created
    }

    /** Convertit [imageFiles] en un PDF unique (ordre conservé). */
    suspend fun imagesToPdf(
        imageFiles: List<File>,
        output: File,
        pageFormat: ImagePageFormat,
        orientation: ImagePageOrientation,
        onProgress: ProgressListener = { _, _ -> },
    ) = withContext(Dispatchers.IO) {
        require(imageFiles.isNotEmpty()) { "No image selected." }
        val destination = output.absoluteFile
        require(destination.name.lowercase().endsWith(".pdf")) { "The output path must have a .pdf extension." }
        imageFiles.forEach { file ->
            require(isSupportedImageFile(file)) { "Unsupported image format: ${file.name}" }
        }
        writeAtomically(destination, ".pdf-images-") { temporary ->
            PDDocument(memorySetting()).use { document ->
                imageFiles.forEachIndexed { index, imageFile ->
                    coroutineContext.ensureActive()
                    val bitmap = BitmapFactory.decodeFile(imageFile.absolutePath)
                        ?: throw IllegalArgumentException("Unreadable image file: ${imageFile.name}")
                    try {
                        val effectiveOrientation = when (orientation) {
                            ImagePageOrientation.PORTRAIT -> ImagePageOrientation.PORTRAIT
                            ImagePageOrientation.LANDSCAPE -> ImagePageOrientation.LANDSCAPE
                            ImagePageOrientation.AUTO ->
                                if (bitmap.width > bitmap.height) ImagePageOrientation.LANDSCAPE else ImagePageOrientation.PORTRAIT
                        }
                        val pageSize = pageSize(pageFormat, effectiveOrientation)
                        val page = PDPage(pageSize)
                        document.addPage(page)
                        val image = JPEGFactory.createFromImage(document, bitmap, 0.92f)
                        val fitted = fitInside(bitmap.width.toFloat(), bitmap.height.toFloat(), pageSize.width, pageSize.height)
                        PDPageContentStream(document, page).use { stream ->
                            stream.drawImage(image, fitted.x, fitted.y, fitted.width, fitted.height)
                        }
                    } finally {
                        bitmap.recycle()
                    }
                    onProgress(index + 1, imageFiles.size)
                }
                coroutineContext.ensureActive()
                document.save(temporary)
            }
        }
    }

    private fun pageSize(format: ImagePageFormat, orientation: ImagePageOrientation): PDRectangle {
        val portrait = when (format) {
            ImagePageFormat.A4 -> PDRectangle(595f, 842f)
            ImagePageFormat.A3 -> PDRectangle(842f, 1191f)
        }
        return when (orientation) {
            ImagePageOrientation.LANDSCAPE -> PDRectangle(portrait.height, portrait.width)
            else -> portrait
        }
    }

    private data class FittedRect(val x: Float, val y: Float, val width: Float, val height: Float)

    private fun fitInside(sourceWidth: Float, sourceHeight: Float, targetWidth: Float, targetHeight: Float): FittedRect {
        val scale = min(targetWidth / sourceWidth, targetHeight / sourceHeight)
        val width = sourceWidth * scale
        val height = sourceHeight * scale
        return FittedRect(
            x = (targetWidth - width) / 2f,
            y = (targetHeight - height) / 2f,
            width = width,
            height = height,
        )
    }

    private fun recompressImages(
        document: PDDocument,
        page: PDPage,
        scanner: ImageDpiScanner,
        replaced: MutableMap<COSStream, PDImageXObject?>,
        visitedForms: MutableSet<COSStream>,
    ) {
        fun recompressResources(resources: PDResources?) {
            if (resources == null) return
            for (name in resources.xObjectNames.toList()) {
                when (val xObject = resources.getXObject(name)) {
                    is PDImageXObject -> {
                        val dpi = scanner.dpiOf(xObject)
                        if (!ImageRecompressor.isCandidate(xObject, dpi)) continue
                        val replacement = if (replaced.containsKey(xObject.cosObject)) {
                            replaced[xObject.cosObject]
                        } else {
                            ImageRecompressor.recompress(document, xObject, dpi)
                                .also { replaced[xObject.cosObject] = it }
                        }
                        if (replacement != null) resources.put(name, replacement)
                    }
                    is PDFormXObject -> {
                        if (visitedForms.add(xObject.cosObject)) recompressResources(xObject.resources)
                    }
                }
            }
        }
        recompressResources(page.resources)
    }

    /** Compresse (Flate) les flux de contenu non filtrés. */
    private fun deflateContentStreams(contents: com.tom_roush.pdfbox.cos.COSBase?) {
        when (contents) {
            is COSStream -> if (contents.filters == null) {
                val data = contents.createInputStream().use { it.readBytes() }
                contents.createOutputStream(COSName.FLATE_DECODE).use { it.write(data) }
            }
            is COSArray -> for (i in 0 until contents.size()) deflateContentStreams(contents.getObject(i))
            else -> Unit
        }
    }

    internal fun validateOutput(source: File, output: File): File {
        require(output.name.lowercase().endsWith(".pdf")) { "The output path must have a .pdf extension." }
        val destination = output.absoluteFile
        require(source.absoluteFile.canonicalFile != destination.canonicalFile) {
            "The output file must be different from the source file."
        }
        return destination
    }

    internal fun applyPageRotations(document: PDDocument, firstPageIndex: Int, rotations: Map<Int, Int>) {
        val pageCount = document.numberOfPages - firstPageIndex
        // Validation complète avant toute modification.
        for ((pageIndex, rotation) in rotations) {
            require(pageIndex >= 0) { "Invalid PDF page index: $pageIndex" }
            require(pageIndex < pageCount) { "PDF page index out of range: $pageIndex" }
            require(rotation in VALID_ROTATIONS) { "Invalid page rotation: $rotation" }
        }
        for ((pageIndex, rotation) in rotations) {
            if (rotation == 0) continue
            val page = document.getPage(firstPageIndex + pageIndex)
            page.rotation = (page.rotation + rotation).mod(360)
        }
    }

    internal fun memorySetting(): MemoryUsageSetting = MemoryUsageSetting.setupTempFileOnly()

    /** Écrit dans un temporaire du même dossier puis renomme ; supprime le temporaire en cas d'échec. */
    internal inline fun writeAtomically(destination: File, prefix: String, write: (File) -> Unit) {
        val directory = destination.absoluteFile.parentFile!!
        directory.mkdirs()
        val temporary = File.createTempFile(prefix, ".pdf", directory)
        try {
            write(temporary)
            Files.move(temporary.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }
}
