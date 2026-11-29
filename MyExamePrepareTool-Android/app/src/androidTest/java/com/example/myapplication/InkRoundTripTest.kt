package com.example.myapplication

import android.graphics.Color
import android.graphics.PointF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class InkRoundTripTest {
    @Test
    fun partialErasingSurvivesPdfReopenAndExistingAnnotationsRemain() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val source = File.createTempFile("exam-test-source-", ".pdf", context.cacheDir)
        val written = File.createTempFile("exam-test-ink-", ".pdf", context.cacheDir)
        val updated = File.createTempFile("exam-test-erase-", ".pdf", context.cacheDir)
        try {
            PDDocument().use { document ->
                val page = PDPage(PDRectangle(640f, 360f)).apply { rotation = 90 }
                page.annotations.add(PDAnnotationText().apply {
                    annotationName = "existing-annotation"
                    rectangle = PDRectangle(20f, 20f, 30f, 30f)
                    contents = "Existing note"
                })
                document.addPage(page)
                document.save(source)
            }
            val stroke = Stroke(listOf(PointF(0.1f, 0.5f), PointF(0.9f, 0.5f)), Color.BLUE, 0.01f)
            ExamPdf.write(source, written, "sample", mapOf(0 to listOf(stroke)))
            val erased = ExamPdf.open(written).use { reopened ->
                val saved = reopened.ink.getValue(0).single()
                assertEquals(stroke.color, saved.color)
                assertEquals(stroke.width, saved.width, 0.0001f)
                assertEquals(0.1f, saved.points.first().x, 0.0001f)
                assertEquals(0.5f, saved.points.first().y, 0.0001f)
                eraseInk(listOf(saved), PointF(0.5f, 0.45f), PointF(0.5f, 0.55f),
                    reopened.sizes.first().ratio, 0.02f)
            }
            assertEquals(2, erased.size)
            assertTrue(erased.first().points.last().x < 0.48f)
            assertTrue(erased.last().points.first().x > 0.52f)
            ExamPdf.write(written, updated, "sample", mapOf(0 to erased))
            PDDocument.load(updated).use { document ->
                val annotations = document.getPage(0).annotations
                assertEquals(3, annotations.size)
                assertEquals("existing-annotation", annotations.first().annotationName)
                annotations.drop(1).forEach {
                    assertEquals(PDAnnotationMarkup.SUB_TYPE_INK, it.subtype)
                    assertNotNull(it.normalAppearanceStream)
                }
            }
            ExamPdf.open(updated).use { assertEquals(2, it.ink.getValue(0).size) }
        } finally {
            listOf(source, written, updated).forEach { it.delete() }
        }
    }
}
