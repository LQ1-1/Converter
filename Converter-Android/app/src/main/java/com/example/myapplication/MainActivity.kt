package com.example.myapplication

import android.content.Context
import android.database.Cursor
import android.widget.CursorAdapter
import android.widget.ListView
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.format.DateUtils
import android.util.LruCache
import android.view.View
import android.view.MotionEvent
import android.widget.FrameLayout
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var files: ExamFiles
    private lateinit var root: LinearLayout
    private val io = Executors.newSingleThreadExecutor()
    private val renderer = Executors.newSingleThreadExecutor()
    private var session: Session? = null
    private var paper: PaperView? = null
    private var drawer: View? = null
    private var toggleDrawer: ((Boolean) -> Unit)? = null
    private var generation = 0
    private var folderRequest: Session? = null
    private var currentUri: Uri? = null

    private class Session(val exam: OpenExam, var preferences: ExamPreferences) {
        val cache = object : LruCache<Pair<Int, Int>, Bitmap>(48 * 1024 * 1024) {
            override fun sizeOf(key: Pair<Int, Int>, value: Bitmap) = value.byteCount
        }
        val requests = mutableSetOf<Pair<Int, Int>>()
        var target = exam.uri
        var targetName = exam.name
        val previous = File(exam.source.parentFile, exam.source.nameWithoutExtension + "-saved.pdf")
        var choosingFolder = false
        @Volatile var folderNeeded = false
        var editingPage = 0
    }

    private val pickPdf = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data ?: return@registerForActivityResult
        val uri = data.data ?: return@registerForActivityResult
        if (result.resultCode == RESULT_OK) {
            files.retain(uri, data.flags)
            open(uri)
        }
    }

    private val pickFolder = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val active = folderRequest ?: session ?: return@registerForActivityResult
        folderRequest = null
        val folder = result.data?.data
        if (folder == null) {
            active.choosingFolder = false
        } else {
            files.retain(folder, result.data?.flags ?: 0)
            io.execute {
                val pending = files.pending(active.exam.id)
                runCatching { files.copyTarget(active.exam.uri, pending, folder) }
                    .onSuccess { onCopied(active, it, pending) }
                    .onFailure { error -> runOnUiThread {
                        active.choosingFolder = false
                        if (active == session) showStatus("无法保存副本。\n${message(error)}")
                    } }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
        files = ExamFiles(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (drawer?.visibility == View.VISIBLE) {
                    toggleDrawer?.invoke(false)
                } else if (session != null || currentUri != null) {
                    generation++
                    closeExam()
                    showRecent()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        if (!readIntent(intent)) showRecent()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
    }

    private fun readIntent(intent: Intent): Boolean {
        val uri = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW } ?: return false
        files.retain(uri, intent.flags)
        open(uri)
        return true
    }

    private fun browsePdf() {
        pickPdf.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
        })
    }

    private fun showRecent() {
        currentUri = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        root.removeAllViews()
        root.setBackgroundColor(0xFFF5F7FA.toInt())
        root.addView(button("浏览 PDF 文件") { browsePdf() })
        root.addView(title("最近编辑"))
        val list = ListView(this).apply {
            setPadding(dp(18), 0, dp(18), dp(18))
            dividerHeight = dp(8)
        }
        val adapter = object : CursorAdapter(this, null, 0) {
            override fun newView(context: Context, cursor: Cursor, parent: ViewGroup): View =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    setBackgroundColor(Color.WHITE)
                    addView(label("").apply { setTypeface(typeface, Typeface.BOLD) })
                    addView(label("").apply { textSize = 13f })
                }

            override fun bindView(view: View, context: Context, cursor: Cursor) {
                val exam = files.recentItem(cursor)
                val card = view as LinearLayout
                (card.getChildAt(0) as TextView).text = exam.name
                val time = DateUtils.getRelativeTimeSpanString(exam.date, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                (card.getChildAt(1) as TextView).text = "第 ${exam.page + 1} 页 · $time"
                card.tag = exam
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, row, _, _ ->
            val uri = (row.tag as RecentExam).uri
            if (uri == null) browsePdf() else open(uri, fromRecent = true)
        }
        list.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { adapter.changeCursor(null) }
        })
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        io.execute {
            val result = runCatching {
                files.recent().also { cursor ->
                    try { cursor.count } catch (error: Exception) { cursor.close(); throw error }
                }
            }
            runOnUiThread {
                if (list.parent !== root || isDestroyed || isFinishing) {
                    result.getOrNull()?.close()
                } else result.onSuccess { cursor ->
                    adapter.changeCursor(cursor)
                    if (cursor.count == 0) {
                        val empty = label("选择 PDF 开始作答。")
                        root.addView(empty)
                        list.emptyView = empty
                    }
                }.onFailure { showStatus("无法加载最近编辑。\n${message(it)}") }
            }
        }
    }

    private fun open(uri: Uri, offerCopy: Boolean = true, fromRecent: Boolean = false) {
        val request = ++generation
        closeExam()
        currentUri = uri
        root.removeAllViews()
        root.addView(title("正在打开试卷"))
        io.execute {
            runCatching { files.open(uri) }.onSuccess { exam ->
                runOnUiThread {
                    if (request != generation || isDestroyed) {
                        exam.pdf.close()
                        exam.source.delete()
                    } else {
                        files.rememberOpenedLocation(exam)
                        val active = Session(exam, files.preferences(exam.id))
                        session = active
                        val previousCopy = if (offerCopy) files.copyFor(exam) else null
                        if (previousCopy == null) showPaper(active)
                        else AlertDialog.Builder(this)
                            .setTitle("找到上次的作答副本")
                            .setPositiveButton("继续作答") { _, _ -> open(previousCopy, false, fromRecent) }
                            .setNegativeButton("打开原卷") { _, _ -> showPaper(active) }
                            .setOnCancelListener { showPaper(active) }
                            .show()
                    }
                }
            }.onFailure { error ->
                runOnUiThread {
                    if (request == generation && !isDestroyed) {
                        showRecent()
                        val dialog = AlertDialog.Builder(this).setTitle("无法打开试卷")
                            .setMessage(message(error))
                        if (fromRecent) {
                            dialog.setPositiveButton("重新选择 PDF") { _, _ -> browsePdf() }
                                .setNegativeButton("取消", null)
                        } else dialog.setPositiveButton("确定", null)
                        dialog.show()
                    }
                }
            }
        }
    }

    private fun showPaper(active: Session) {
        root.removeAllViews()
        root.setBackgroundColor(Color.WHITE)
        val view = PaperView(
            this, active.exam.pdf.sizes, active.preferences,
            bitmap = { page, width -> image(active, page, width) },
            navigated = { position ->
                active.preferences = active.preferences.copy(position = position)
                val preferences = active.preferences
                io.execute { files.remember(active.exam.id, preferences) }
            }
        )
        paper = view
        view.startInk(active.exam.pdf.ink)
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(button("返回") {
            generation++
            closeExam()
            showRecent()
        })
        header.addView(title(active.targetName).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(button("设置") { settings(active, view) })
        val surface = FrameLayout(this)
        root.addView(surface, LinearLayout.LayoutParams(-1, -1))
        surface.addView(view, FrameLayout.LayoutParams(-1, -1))
        val overlay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        surface.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            isClickable = true
            visibility = View.GONE
        }
        drawer = panel
        overlay.addView(panel)
        panel.addView(header)
        header.addView(button("保存") {
            saveInk(active, view.ink, view.readingPosition().page)
        })

        val tools = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val pen = button("笔 ✓") {}
        val eraser = button("橡皮") {}
        pen.setOnClickListener { view.eraser = false; pen.text = "笔 ✓"; eraser.text = "橡皮" }
        eraser.setOnClickListener { view.eraser = true; eraser.text = "橡皮 ✓"; pen.text = "笔" }
        tools.addView(pen)
        tools.addView(eraser)
        tools.addView(button("颜色") { chooseColor(view) })
        tools.addView(button("粗细") { chooseWidth(view) })
        tools.addView(button("撤销") { view.undo() })
        tools.addView(button("重做") { view.redo() })
        panel.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tools)
        })
        val handle = button("工具 ▾") {}
        overlay.addView(handle, LinearLayout.LayoutParams(-2, dp(40)).apply { gravity = Gravity.END })
        fun expand(open: Boolean) {
            panel.visibility = if (open) View.VISIBLE else View.GONE
            handle.text = if (open) "收起 ▴" else "工具 ▾"
        }
        toggleDrawer = ::expand
        handle.setOnClickListener { expand(panel.visibility != View.VISIBLE) }
        var downY = 0f
        handle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = event.rawY
                MotionEvent.ACTION_UP -> {
                    val delta = event.rawY - downY
                    if (kotlin.math.abs(delta) > android.view.ViewConfiguration.get(this).scaledTouchSlop)
                        expand(delta > 0) else v.performClick()
                }
            }
            true
        }
        orient(active.preferences)
    }

    private fun image(active: Session, page: Int, width: Int): Bitmap? {
        val key = page to width.coerceAtLeast(1)
        val cached = active.cache.get(key)
        if (cached != null) return cached
        if (active.requests.add(key)) {
            renderer.execute {
                val result = runCatching { active.exam.pdf.render(key.first, key.second) }
                runOnUiThread {
                    if (active == session && !isDestroyed) {
                        result.onSuccess {
                            active.requests.remove(key)
                            active.cache.put(key, it)
                            paper?.invalidate()
                        }.onFailure { showStatus("第 ${page + 1} 页无法显示。\n${message(it)}") }
                    }
                }
            }
        }
        return active.cache.snapshot().entries.lastOrNull { it.key.first == page }?.value
    }

    private fun settings(active: Session, view: PaperView) {
        val options = arrayOf("横屏（关闭时为竖屏）", "左右翻页（关闭时为上下滚动）")
        AlertDialog.Builder(this).setTitle("当前试卷")
            .setMultiChoiceItems(options, booleanArrayOf(active.preferences.landscape, active.preferences.horizontal)) {
                _, option, checked ->
                active.preferences = if (option == 0) active.preferences.copy(landscape = checked)
                    else active.preferences.copy(horizontal = checked)
                view.useHorizontal(active.preferences.horizontal)
                val preferences = active.preferences
                io.execute { files.remember(active.exam.id, preferences) }
                orient(active.preferences)
            }
            .setPositiveButton("完成", null)
            .setNeutralButton("清空笔迹") { _, _ ->
                AlertDialog.Builder(this).setTitle("清空这份试卷的笔迹？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清空") { _, _ -> view.clear() }
                    .show()
            }.show()
    }

    private fun chooseColor(view: PaperView) {
        val names = arrayOf("蓝色", "黑色", "红色", "绿色", "紫色")
        val colors = intArrayOf(0xFF1247AB.toInt(), Color.BLACK, 0xFFD52A30.toInt(), 0xFF197442.toInt(), 0xFF7438A5.toInt())
        AlertDialog.Builder(this).setTitle("笔迹颜色")
            .setSingleChoiceItems(names, colors.indexOf(view.penColor)) { dialog, index ->
                view.penColor = colors[index]
                dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    private fun chooseWidth(view: PaperView) {
        val widths = floatArrayOf(0.002f, 0.004f, 0.007f, 0.010f)
        AlertDialog.Builder(this).setTitle("笔迹粗细")
            .setSingleChoiceItems(arrayOf("细", "中", "粗", "特粗"), widths.indexOfFirst { it == view.penWidth }) { dialog, index ->
                view.penWidth = widths[index]
                dialog.dismiss()
            }.setNegativeButton("取消", null).show()
    }

    private fun saveInk(active: Session, ink: Ink, page: Int) {
        if (active.choosingFolder) return
        io.execute {
            active.editingPage = page
            val pending = try {
                files.stage(active.exam, ink)
            } catch (error: Exception) {
                runOnUiThread { if (active == session) showStatus("无法暂存笔迹。\n${message(error)}") }
                return@execute
            }
            files.markEdited(active.exam.id, active.targetName, page, active.target)
            if (active.folderNeeded) {
                runOnUiThread { if (active == session && !isDestroyed) requestFolder(active) }
                return@execute
            }

            try {
                val original = active.previous.takeIf(File::exists) ?: active.exam.source
                files.overwrite(active.target, pending, original)
            } catch (_: Exception) {
                runCatching { files.copyTarget(active.exam.uri, pending) }
                    .onSuccess { onCopied(active, it, pending) }
                    .onFailure {
                        active.folderNeeded = true
                        runOnUiThread { if (active == session && !isDestroyed) requestFolder(active) }
                    }
                return@execute
            }
            completeSave(active, pending)
        }
    }

    private fun requestFolder(active: Session) {
        if (active.choosingFolder) return
        active.choosingFolder = true
        AlertDialog.Builder(this)
            .setTitle("需要选择保存目录")
            .setMessage("无法写回 PDF，也无法在原目录自动创建副本。请选择原目录或另一个可写的目录。")
            .setNegativeButton("稍后") { _, _ -> active.choosingFolder = false }
            .setPositiveButton("选择目录") { _, _ ->
                folderRequest = active
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                )
                val parent = files.originalParent(active.exam.uri)
                if (parent != null) intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, parent)
                pickFolder.launch(intent)
            }.setOnCancelListener { active.choosingFolder = false }.show()
    }

    private fun onCopied(active: Session, uri: Uri, pending: File) {
        files.retain(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        files.rememberCopy(active.exam, uri)
        active.target = uri
        active.targetName = files.displayName(uri)
        active.folderNeeded = false
        files.markEdited(active.exam.id, active.targetName, active.editingPage, active.target)
        completeSave(active, pending)
    }

    private fun completeSave(active: Session, pending: File) {
        if (!pending.renameTo(active.previous)) {
            runCatching { pending.copyTo(active.previous, overwrite = true) }
                .onSuccess { pending.delete() }
        }
        runOnUiThread {
            active.choosingFolder = false
        }
    }

    private fun closeExam() {
        val active = session ?: return
        paper?.publishPosition()
        session = null
        paper = null
        drawer = null
        toggleDrawer = null
        renderer.execute {
            active.exam.pdf.close()
            io.execute {
                active.exam.source.delete()
                active.previous.delete()
            }
        }
    }

    override fun onStop() {
        paper?.publishPosition()
        super.onStop()
    }

    override fun onDestroy() {
        generation++
        closeExam()
        renderer.execute { io.shutdown() }
        renderer.shutdown()
        super.onDestroy()
    }

    private fun orient(preferences: ExamPreferences) {
        requestedOrientation = if (preferences.landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    private fun showStatus(message: String) {
        if (!isDestroyed && !isFinishing) AlertDialog.Builder(this)
            .setMessage(message).setPositiveButton("确定", null).show()
    }
    private fun message(error: Throwable) = error.localizedMessage ?: "请重试。"
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun title(value: String) = label(value).apply {
        textSize = 19f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun label(value: String) = TextView(this).apply {
        text = value
        textSize = 15f
        setTextColor(0xFF182E42.toInt())
        layoutParams = ViewGroup.LayoutParams(-1, -2)
    }

    private fun button(value: String, action: () -> Unit) = Button(this).apply {
        text = value
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(9), 0, dp(9), 0)
        setOnClickListener { action() }
    }
}
