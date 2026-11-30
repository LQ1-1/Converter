package com.example.myapplication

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
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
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
    private var saveStatus: TextView? = null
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

    private val pickFolder = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val active = folderRequest ?: session ?: return@registerForActivityResult
        folderRequest = null
        val folder = result.data?.data
        if (folder == null) {
            active.choosingFolder = false
            if (active == session) showStatus("笔迹暂存在本机。可重试保存。")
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
                if (session != null || currentUri != null) {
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

    private fun showRecent() {
        currentUri = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        root.removeAllViews()
        root.setBackgroundColor(0xFFF5F7FA.toInt())
        root.addView(title("最近编辑的试卷"))
        val items = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), 0, dp(18), dp(18))
        }
        val recent = files.recent()
        if (recent.isEmpty()) items.addView(label("从三星「我的文件」打开 PDF 开始作答。"))
        else {
            recent.forEach { exam ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    setBackgroundColor(Color.WHITE)
                }
                card.addView(label(exam.name).apply { setTypeface(typeface, Typeface.BOLD) })
                val time = DateUtils.getRelativeTimeSpanString(exam.date, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                card.addView(label("第 ${exam.page + 1} 页 · $time").apply { textSize = 13f })
                items.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        }
        root.addView(ScrollView(this).apply { addView(items) })
    }

    private fun open(uri: Uri, offerCopy: Boolean = true) {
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
                        val active = Session(exam, files.preferences(exam.id))
                        session = active
                        val previousCopy = if (offerCopy) files.copyFor(exam) else null
                        if (previousCopy == null) showPaper(active)
                        else AlertDialog.Builder(this)
                            .setTitle("找到上次的作答副本")
                            .setPositiveButton("继续作答") { _, _ -> open(previousCopy, false) }
                            .setNegativeButton("打开原卷") { _, _ -> showPaper(active) }
                            .setOnCancelListener { showPaper(active) }
                            .show()
                    }
                }
            }.onFailure { error ->
                runOnUiThread {
                    if (request == generation && !isDestroyed) {
                        showRecent()
                        AlertDialog.Builder(this).setTitle("无法打开试卷")
                            .setMessage(message(error)).setPositiveButton("确定", null).show()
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
            changed = { ink, page -> saveInk(active, ink, page) },
            navigated = { position ->
                active.preferences = active.preferences.copy(position = position)
                files.remember(active.exam.id, active.preferences)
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
        root.addView(header)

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
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tools)
        })
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        saveStatus = label("").apply {
            textSize = 12f
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { if (active.folderNeeded) requestFolder(active) }
            isClickable = true
        }
        root.addView(saveStatus)
        orient(active.preferences)
        if (files.pending(active.exam.id).exists() && files.copyFor(active.exam) == null) {
            saveInk(active, active.exam.pdf.ink, active.preferences.position.page)
        } else showStatus("第 ${active.preferences.position.page + 1} 页 · 已打开")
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
                files.remember(active.exam.id, active.preferences)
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
        showStatus("正在自动保存…")
        io.execute {
            active.editingPage = page
            val pending = try {
                files.stage(active.exam, ink)
            } catch (error: Exception) {
                runOnUiThread { if (active == session) showStatus("无法暂存笔迹。\n${message(error)}") }
                return@execute
            }
            files.markEdited(active.exam.id, active.targetName, page)
            if (active.folderNeeded) {
                runOnUiThread { if (active == session) showStatus("笔迹暂存在本机。点此选择保存目录。") }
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
        showStatus("笔迹暂存在本机。点此选择保存目录。")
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
        files.markEdited(active.exam.id, active.targetName, active.editingPage)
        completeSave(active, pending)
    }

    private fun completeSave(active: Session, pending: File) {
        if (!pending.renameTo(active.previous)) {
            runCatching { pending.copyTo(active.previous, overwrite = true) }
                .onSuccess { pending.delete() }
        }
        runOnUiThread {
            active.choosingFolder = false
            if (active == session) showStatus("已保存 · ${active.targetName}")
        }
    }

    private fun closeExam() {
        val active = session ?: return
        paper?.publishPosition()
        session = null
        paper = null
        saveStatus = null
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

    private fun showStatus(message: String) { saveStatus?.text = message }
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
