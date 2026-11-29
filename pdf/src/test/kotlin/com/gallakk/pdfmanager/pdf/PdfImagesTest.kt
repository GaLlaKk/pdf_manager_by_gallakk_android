package com.gallakk.pdfmanager.pdf

import android.graphics.Bitmap
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfImagesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun createImage(name: String, width: Int, height: Int): File {
        val file = File(tmp.root, name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    private fun createPdf(name: String, pages: Int): File {
        val file = File(tmp.root, name)
        PDDocument().use { document ->
            repeat(pages) { document.addPage(PDPage(PDRectangle(500f, 700f))) }
            document.save(file)
        }
        return file
    }

    @Test
    fun imagesToPdfKeepsOrderAndAutoOrientation() = runBlocking {
        val landscape = createImage("a.png", 1200, 600)
        val portrait = createImage("b.png", 600, 1200)
        val out = File(tmp.root, "images.pdf")
        PdfManagerService.imagesToPdf(
            imageFiles = listOf(landscape, portrait),
            output = out,
            pageFormat = ImagePageFormat.A4,
            orientation = ImagePageOrientation.AUTO,
        )
        PDDocument.load(out).use { document ->
            assertEquals(2, document.numberOfPages)
            assertTrue(document.getPage(0).mediaBox.width > document.getPage(0).mediaBox.height)
            assertTrue(document.getPage(1).mediaBox.height > document.getPage(1).mediaBox.width)
        }
    }

    @Test
    fun imagesToPdfRejectsUnsupportedFormat() {
        val text = File(tmp.root, "x.txt").apply { writeText("no") }
        val out = File(tmp.root, "out.pdf")
        try {
            runBlocking {
                PdfManagerService.imagesToPdf(
                    imageFiles = listOf(text),
                    output = out,
                    pageFormat = ImagePageFormat.A4,
                    orientation = ImagePageOrientation.PORTRAIT,
                )
            }
            throw AssertionError("IllegalArgumentException attendue")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun exportPdfPagesAsImagesUsesPaddedNaming() = runBlocking {
        val pdf = createPdf("doc.pdf", 12)
        val out = tmp.newFolder("images")
        val files = PdfManagerService.exportPdfPagesAsImages(pdf, out)
        assertEquals(12, files.size)
        assertEquals("doc_01.png", files.first().name)
        assertEquals("doc_12.png", files.last().name)
    }
}

