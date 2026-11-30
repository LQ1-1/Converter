package com.example.myapplication

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationMarkup
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import com.tom_roush.pdfbox.rendering.PDFRenderer
import java.io.Closeable
import java.io.File
import kotlin.math.ceil
import kotlin.math.hypot

data class Stroke(val points: List<PointF>, val color: Int, val width: Float)

data class PageSize(val width: Float, val height: Float) {
    val ratio get() = width / height
}

typealias Ink = Map<Int, List<Stroke>>

class ExamPdf private constructor(
    private val document: PDDocument,
    val sizes: List<PageSize>,
    val ink: Ink,
    val embeddedId: String?
) : Closeable {
    private val renderer = PDFRenderer(document).apply { isSubsamplingAllowed = true }

    fun render(page: Int, width: Int): Bitmap {
        return renderer.renderImage(page, width / sizes[page].width)
    }

    override fun close() = document.close()

    companion object {
        const val ID_KEY = "ExamPrepareDocumentID"
        private const val INK_NAME = "ExamPrepare-Ink-"

        fun open(file: File): ExamPdf {
            val document = load(file)
            try {
                if (document.numberOfPages == 0) throw ExamFileException(R.string.empty_pdf)
                val ink = mutableMapOf<Int, List<Stroke>>()
                val sizes = document.pages.mapIndexed { index, page ->
                    val geometry = PageGeometry(page)
                    val annotations = page.annotations
                    val managed = annotations.filter(::isExamInk)
                    val strokes = managed.filterIsInstance<PDAnnotationMarkup>().flatMap { annotation ->
                        val rgb = runCatching { annotation.color.toRGB() or Color.BLACK }
                            .getOrDefault(Color.BLACK)
                        val width = (annotation.borderStyle?.width ?: 2f) / geometry.size.width
                        annotation.inkList.orEmpty().mapNotNull { coordinates ->
                            val points = coordinates.toList().chunked(2).filter { it.size == 2 }
                                .map { geometry.fraction(it[0], it[1]) }
                            points.takeIf { it.isNotEmpty() }?.let { Stroke(it, rgb, width) }
                        }
                    }
                    if (strokes.isNotEmpty()) ink[index] = strokes
                    if (managed.isNotEmpty()) page.annotations = annotations.filterNot(::isExamInk)
                    geometry.size
                }
                return ExamPdf(document, sizes, ink, document.documentInformation.getCustomMetadataValue(ID_KEY))
            } catch (error: Exception) {
                document.close()
                throw error
            }
        }

        fun write(source: File, destination: File, id: String, ink: Ink) {
            load(source).use { document ->
                document.documentInformation.setCustomMetadataValue(ID_KEY, id)
                document.pages.forEachIndexed { index, page ->
                    val retained = page.annotations.filterNot(::isExamInk)
                    val geometry = PageGeometry(page)
                    val edited = ink[index].orEmpty().mapIndexed { strokeIndex, stroke ->
                        val annotation = annotation(document, geometry, stroke, index, strokeIndex)
                        annotation.setPage(page)
                        annotation
                    }
                    page.annotations = retained + edited
                }
                document.save(destination)
            }
        }

        private fun load(file: File): PDDocument = PDDocument.load(
            file, MemoryUsageSetting.setupMixed(24L * 1024 * 1024).setTempDir(file.parentFile)
        )

        private fun isExamInk(annotation: com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotation): Boolean =
            annotation.annotationName?.startsWith(INK_NAME) == true

        private fun annotation(
            document: PDDocument, geometry: PageGeometry, stroke: Stroke, page: Int, index: Int
        ): PDAnnotationMarkup {
            val points = stroke.points.map { geometry.pdf(it) }.toMutableList()
            val first = points.first()
            if (points.all { it == first }) {
                points.add(PointF(first.x + 0.01f, first.y))
            }
            val width = stroke.width * geometry.size.width
            val left = points.minOf { it.x } - width
            val bottom = points.minOf { it.y } - width
            val right = points.maxOf { it.x } + width
            val top = points.maxOf { it.y } + width
            val rgb = floatArrayOf(
                Color.red(stroke.color) / 255f, Color.green(stroke.color) / 255f,
                Color.blue(stroke.color) / 255f
            )

            val appearance = PDAppearanceStream(document).apply {
                bBox = PDRectangle(right - left, top - bottom)
                resources = PDResources()
            }
            PDPageContentStream(document, appearance).use { content ->
                content.setStrokingColor(rgb[0], rgb[1], rgb[2])
                content.setLineWidth(width)
                content.setLineCapStyle(1)
                content.setLineJoinStyle(1)
                content.moveTo(first.x - left, first.y - bottom)
                points.drop(1).forEach { content.lineTo(it.x - left, it.y - bottom) }
                content.stroke()
            }

            return PDAnnotationMarkup().apply {
                cosObject.setName(COSName.SUBTYPE, PDAnnotationMarkup.SUB_TYPE_INK)
                annotationName = "$INK_NAME$page-$index"
                rectangle = PDRectangle(left, bottom, right - left, top - bottom)
                color = PDColor(rgb, PDDeviceRGB.INSTANCE)
                borderStyle = PDBorderStyleDictionary().apply { this.width = width }
                isPrinted = true
                inkList = arrayOf(points.flatMap { listOf(it.x, it.y) }.toFloatArray())
                this.appearance = PDAppearanceDictionary().apply { setNormalAppearance(appearance) }
            }
        }
    }
}

private class PageGeometry(page: PDPage) {
    private val box = page.cropBox
    private val rotation = ((page.rotation % 360) + 360) % 360
    val size = when (rotation) {
        90, 270 -> PageSize(box.height, box.width)
        else -> PageSize(box.width, box.height)
    }

    fun pdf(point: PointF): PointF {
        val x = point.x
        val y = point.y
        val rotated = when (rotation) {
            90 -> PointF(y, x)
            180 -> PointF(1 - x, y)
            270 -> PointF(1 - y, 1 - x)
            else -> PointF(x, 1 - y)
        }
        return PointF(box.lowerLeftX + rotated.x * box.width, box.lowerLeftY + rotated.y * box.height)
    }

    fun fraction(x: Float, y: Float): PointF {
        val u = (x - box.lowerLeftX) / box.width
        val v = (y - box.lowerLeftY) / box.height
        return when (rotation) {
            90 -> PointF(v, u)
            180 -> PointF(1 - u, v)
            270 -> PointF(1 - v, 1 - u)
            else -> PointF(u, 1 - v)
        }
    }
}

fun eraseInk(
    strokes: List<Stroke>, from: PointF, to: PointF, ratio: Float, radius: Float
): List<Stroke> {
    val dx = to.x - from.x
    val dy = (to.y - from.y) / ratio
    val lengthSquared = dx * dx + dy * dy

    return strokes.flatMap { stroke ->
        val reach = radius + stroke.width / 2
        fun hit(point: PointF): Boolean {
            val px = point.x - from.x
            val py = (point.y - from.y) / ratio
            val projection = if (lengthSquared == 0f) 0f
                else ((px * dx + py * dy) / lengthSquared).coerceIn(0f, 1f)
            return hypot(px - projection * dx, py - projection * dy) <= reach
        }

        val xs = stroke.points.map { it.x }
        val ys = stroke.points.map { it.y }
        if (xs.max() < minOf(from.x, to.x) - reach ||
            xs.min() > maxOf(from.x, to.x) + reach ||
            ys.max() < minOf(from.y, to.y) - reach * ratio ||
            ys.min() > maxOf(from.y, to.y) + reach * ratio
        ) return@flatMap listOf(stroke)

        val visible = mutableListOf<Stroke>()
        var segment = mutableListOf<PointF>()
        var removed = false
        fun add(point: PointF) {
            if (hit(point)) {
                removed = true
                if (segment.isNotEmpty()) visible.add(stroke.copy(points = segment))
                segment = mutableListOf()
            } else {
                segment.add(point)
            }
        }

        add(stroke.points.first())
        stroke.points.zipWithNext { start, end ->
            val x = end.x - start.x
            val y = end.y - start.y
            val samples = ceil(hypot(x, y / ratio) / (reach / 5)).toInt().coerceAtLeast(1)
            for (i in 1..samples) {
                val t = i.toFloat() / samples
                add(PointF(start.x + x * t, start.y + y * t))
            }
        }
        if (segment.isNotEmpty()) visible.add(stroke.copy(points = segment))
        if (removed) visible else listOf(stroke)
    }
}
