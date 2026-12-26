package com.example.myapplication

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

class PaperView(
    context: Context,
    private val sizes: List<PageSize>,
    initial: ExamPreferences,
    private val bitmap: (Int, Int) -> Bitmap?,
    private val navigated: (ReadingPosition) -> Unit
) : View(context) {
    var penColor = 0xFF1247AB.toInt()
    var penWidth = 0.004f
    var eraser = false
    var ink: Ink = emptyMap()
        private set
    private var savedInk: Ink = emptyMap()
    val hasUnsavedChanges: Boolean get() = ink != savedInk
    private val undo = ArrayDeque<Ink>()
    private val redo = ArrayDeque<Ink>()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val photo = Paint(Paint.FILTER_BITMAP_FLAG)

    fun setNightMode(night: Boolean) {
        setBackgroundColor(if (night) 0xFF10151A.toInt() else 0xFFE3E8EC.toInt())
    }

    private var horizontal = initial.horizontal
    private var page = initial.position.page.coerceIn(sizes.indices)
    private var initialPosition: ReadingPosition? = initial.position
    private val gap = 12f * resources.displayMetrics.density
    private var pageWidths = FloatArray(sizes.size)
    private var pageHeights = FloatArray(sizes.size)
    private var pageStarts = FloatArray(sizes.size)
    private var contentHeight = 0f
    private var scroll = 0f
    private var pageOffset = 0f
    private var slide = 0f
    private var zoom = 1f
    private var zoomPage = page
    private var zoomX = 0f
    private var zoomY = 0f
    private var pointer = -1
    private var holdFingers = false
    private var strokePage = -1
    private var erasingStroke = false
    private var beforeStroke: Ink = emptyMap()
    private var points = mutableListOf<PointF>()
    private var lastX = 0f
    private var lastY = 0f
    private var pinch = 0f
    private var pinched = false

    init {
        setBackgroundColor(0xFFE3E8EC.toInt())
        isFocusable = true
        contentDescription = context.getString(R.string.paper_description)
    }

    fun startInk(current: Ink) { ink = current; savedInk = current; invalidate() }

    fun markSaved(saved: Ink) { savedInk = saved }

    fun useHorizontal(value: Boolean) {
        if (value == horizontal) return
        val current = readingPosition()
        horizontal = value
        restore(current)
        publishPosition()
        invalidate()
    }

    fun readingPosition(): ReadingPosition {
        if (horizontal) return ReadingPosition(page, if (pageHeights[page] > 0) pageOffset / pageHeights[page] else 0f)
        if (zoom > 1f) return ReadingPosition(zoomPage, fractionAtTop(zoomPage))
        return ReadingPosition(verticalPage(), fractionAtTop(verticalPage()))
    }

    private fun fractionAtTop(index: Int): Float =
        ((scroll - pageStarts[index]) / pageHeights[index]).takeIf { it.isFinite() }
            ?.coerceIn(0f, 1f) ?: 0f

    private fun verticalPage(): Int {
        val start = pageStarts.binarySearch(scroll + gap + 0.01f)
        return (if (start >= 0) start else -start - 2).coerceIn(sizes.indices)
    }

    fun undo() {
        val old = undo.removeLastOrNull() ?: return
        redo.addLast(ink)
        ink = old
        invalidate()
    }

    fun redo() {
        val restored = redo.removeLastOrNull() ?: return
        undo.addLast(ink)
        ink = restored
        invalidate()
    }

    fun clear() {
        if (ink.isEmpty()) return
        val before = ink
        ink = emptyMap()
        record(before)
    }

    private fun record(before: Ink) {
        if (before == ink) return
        undo.addLast(before)
        if (undo.size > 100) undo.removeFirst()
        redo.clear()

        invalidate()
    }

    fun publishPosition() = navigated(readingPosition())

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val current = initialPosition ?: readingPosition()
        initialPosition = null
        var top = 0f
        sizes.forEachIndexed { i, size ->
            val scale = if (w > h) w / size.width else min(w / size.width, h / size.height)
            pageWidths[i] = size.width * scale
            pageHeights[i] = size.height * scale
            pageStarts[i] = top
            top += pageHeights[i] + gap
        }
        contentHeight = top - gap
        restore(current)
    }

    private fun restore(position: ReadingPosition) {
        page = position.page.coerceIn(sizes.indices)
        scroll = (pageStarts[page] + pageHeights[page] * position.offset).coerceIn(0f, maxScroll())
        pageOffset = (pageHeights[page] * position.offset).coerceIn(0f, maxPageOffset())
        zoom = 1f
        slide = 0f
    }

    private fun maxPageOffset() = (pageHeights[page] - height).coerceAtLeast(0f)

    private fun maxScroll() = (contentHeight - height).coerceAtLeast(0f)

    private fun baseRect(index: Int): RectF {
        val w = pageWidths[index]
        val h = pageHeights[index]
        val x = (width - w) / 2f + if (horizontal) (index - page) * (width + gap) + slide else 0f
        val y = if (!horizontal) pageStarts[index] - scroll
            else (height - h).coerceAtLeast(0f) / 2f - if (index == page) pageOffset else 0f
        return RectF(x, y, x + w, y + h)
    }

    private fun pageRect(index: Int): RectF {
        if (zoom <= 1f || index != zoomPage) return baseRect(index)
        return RectF(zoomX, zoomY, zoomX + zoom * pageWidths[index], zoomY + zoom * pageHeights[index])
    }

    private fun visiblePages(): IntRange = when {
        zoom > 1f -> zoomPage..zoomPage
        horizontal -> (page - 1).coerceAtLeast(0)..(page + 1).coerceAtMost(sizes.lastIndex)
        else -> {
            val first = verticalPage()
            var last = first
            while (last < sizes.lastIndex && pageStarts[last + 1] < scroll + height) last++
            first..last
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (index in visiblePages()) {
            val area = pageRect(index)
            if (area.bottom <= 0f || area.top >= height || area.right <= 0f || area.left >= width) continue
            brush.style = Paint.Style.FILL
            brush.color = Color.WHITE
            canvas.drawRect(area, brush)
            val requested = if (zoom > 1f) 2400 else min(1440, width)
            bitmap(index, requested)?.let { canvas.drawBitmap(it, null, area, photo) }
            canvas.save()
            canvas.clipRect(area)
            ink[index].orEmpty().forEach { drawStroke(canvas, area, it) }
            if (pointer != -1 && index == strokePage && !erasingStroke && points.isNotEmpty()) {
                drawStroke(canvas, area, Stroke(points, penColor, penWidth))
            }
            canvas.restore()
        }
    }

    private fun drawStroke(canvas: Canvas, area: RectF, stroke: Stroke) {
        val path = Path()
        val first = stroke.points.first()
        val x = area.left + first.x * area.width()
        val y = area.top + first.y * area.height()
        brush.color = stroke.color
        brush.strokeWidth = stroke.width * area.width()
        if (stroke.points.size == 1) {
            brush.style = Paint.Style.FILL
            canvas.drawCircle(x, y, brush.strokeWidth / 2, brush)
            return
        }
        path.moveTo(x, y)
        stroke.points.drop(1).forEach {
            path.lineTo(area.left + it.x * area.width(), area.top + it.y * area.height())
        }
        brush.style = Paint.Style.STROKE
        canvas.drawPath(path, brush)
    }

    private fun findPage(x: Float, y: Float): Int? =
        visiblePages().firstOrNull { pageRect(it).contains(x, y) }

    private fun updateStroke(x: Float, y: Float) {
        if (strokePage !in sizes.indices) return
        val area = pageRect(strokePage)
        val point = PointF(((x - area.left) / area.width()).coerceIn(0f, 1f),
            ((y - area.top) / area.height()).coerceIn(0f, 1f))
        val previous = points.lastOrNull() ?: point
        if (erasingStroke) {
            val radius = 11 * resources.displayMetrics.density / area.width()
            val current = ink[strokePage].orEmpty()
            val remaining = eraseInk(current, previous, point, sizes[strokePage].ratio, radius)
            if (remaining != current) {
                ink = if (remaining.isEmpty()) ink - strokePage else ink + (strokePage to remaining)
            }
        }
        if (points.lastOrNull() != point) points.add(point)
        invalidate()
    }

    private fun finishStroke(cancel: Boolean) {
        if (strokePage in sizes.indices) {
            if (cancel) ink = beforeStroke
            else {
                if (!erasingStroke && points.isNotEmpty()) {
                    ink = ink + (strokePage to (ink[strokePage].orEmpty() +
                        Stroke(points.toList(), penColor, penWidth)))
                }
                record(beforeStroke)
            }
        }
        points.clear()
        strokePage = -1
        pointer = -1
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val index = event.actionIndex
        if (action == MotionEvent.ACTION_CANCEL) {
            if (pointer != -1) finishStroke(true)
            holdFingers = false
            slide = 0f
            pinch = 0f
            invalidate()
            return true
        }
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) &&
            event.getToolType(index) in listOf(MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER) &&
            pointer == -1
        ) {
            slide = 0f
            pinch = 0f
            pointer = event.getPointerId(index)
            holdFingers = true
            erasingStroke = eraser || event.getToolType(index) == MotionEvent.TOOL_TYPE_ERASER
            strokePage = findPage(event.getX(index), event.getY(index)) ?: -1
            beforeStroke = ink
            points.clear()
            updateStroke(event.getX(index), event.getY(index))
            return true
        }

        if (pointer != -1) {
            val active = event.findPointerIndex(pointer)
            if (active != -1 && action == MotionEvent.ACTION_MOVE) {
                for (sample in 0 until event.historySize) {
                    updateStroke(event.getHistoricalX(active, sample), event.getHistoricalY(active, sample))
                }
                updateStroke(event.getX(active), event.getY(active))
            }
            if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) &&
                event.getPointerId(index) == pointer
            ) {
                updateStroke(event.getX(index), event.getY(index))
                finishStroke(false)
            }
        }
        if (holdFingers) {
            if (action == MotionEvent.ACTION_UP) holdFingers = false
            return true
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                slide = 0f
                pinched = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    pinch = span(event)
                    pinched = true
                    slide = 0f
                    lastX = (event.getX(0) + event.getX(1)) / 2
                    lastY = (event.getY(0) + event.getY(1)) / 2
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount == 2 && pinch > 0f) {
                    val distance = span(event)
                    val x = (event.getX(0) + event.getX(1)) / 2
                    val y = (event.getY(0) + event.getY(1)) / 2
                    scaleBy(distance / pinch, x, y)
                    pinch = distance
                    lastX = x
                    lastY = y
                } else if (event.pointerCount == 1 && pinch == 0f) {
                    val dx = event.x - lastX
                    val dy = event.y - lastY
                    if (zoom > 1f) {
                        zoomX += dx
                        zoomY += dy
                        boundZoom()
                    } else if (!pinched) {
                        if (horizontal) {
                            pageOffset = (pageOffset - dy).coerceIn(0f, maxPageOffset())
                            slide = (slide + dx).coerceIn(-width.toFloat(), width.toFloat())
                            if (page == 0 && slide > 0 || page == sizes.lastIndex && slide < 0) slide = 0f
                        } else {
                            scroll = (scroll - dy).coerceIn(0f, maxScroll())
                        }
                    }
                    lastX = event.x
                    lastY = event.y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                pinch = 0f
                if (event.pointerCount == 2) {
                    val other = 1 - index
                    lastX = event.getX(other)
                    lastY = event.getY(other)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (horizontal && !pinched && zoom <= 1f && abs(slide) > width * 0.16f) {
                    pageOffset = 0f
                    page = (page + if (slide < 0f) 1 else -1).coerceIn(sizes.indices)
                }
                slide = 0f
                publishPosition()
            }
        }
        invalidate()
        return true
    }

    private fun span(event: MotionEvent) = hypot(event.getX(1) - event.getX(0), event.getY(1) - event.getY(0))

    private fun scaleBy(factor: Float, x: Float, y: Float) {
        val next = (zoom * factor).coerceIn(1f, 5f)
        if (next <= 1f) {
            zoom = 1f
            return
        }
        if (zoom <= 1f) zoomPage = findPage(lastX, lastY) ?: readingPosition().page
        val previous = pageRect(zoomPage)
        zoomX = x - (lastX - previous.left) * next / zoom
        zoomY = y - (lastY - previous.top) * next / zoom
        zoom = next
        boundZoom()
    }

    private fun boundZoom() {
        val w = zoom * pageWidths[zoomPage]
        val h = zoom * pageHeights[zoomPage]
        zoomX = if (w <= width) (width - w) / 2 else zoomX.coerceIn(width - w, 0f)
        zoomY = if (h <= height) (height - h) / 2 else zoomY.coerceIn(height - h, 0f)
    }
}
