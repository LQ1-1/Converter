package com.example.myapplication

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.util.TypedValue
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.core.view.WindowCompat
import java.text.DateFormat
import java.util.Date
import java.util.Locale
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
import androidx.core.view.WindowInsetsControllerCompat
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var files: ExamFiles
    private val appearance by lazy { getSharedPreferences("appearance", MODE_PRIVATE) }
    private var locale = Locale.SIMPLIFIED_CHINESE
    private var night = false
    private lateinit var ui: Context
    private val homeColor get() = if (night) 0xFF12171D.toInt() else 0xFFF5F7FA.toInt()
    private val surfaceColor get() = if (night) 0xFF222A33.toInt() else Color.WHITE
    private val textColor get() = if (night) 0xFFE9EFF6.toInt() else 0xFF182E42.toInt()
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
    private var confirmingExit = false
    private var quitting = false
    private val backColor get() = if (night) 0xFFB71C1C.toInt() else 0xFF8B0000.toInt()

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
        var savingInk: Ink? = null
        var exitAfterSave: (() -> Unit)? = null
        fun cancelPendingExit() { exitAfterSave = null }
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
            active.cancelPendingExit()
        } else {
            files.retain(folder, result.data?.flags ?: 0)
            io.execute {
                val pending = files.pending(active.exam.id)
                runCatching { files.copyTarget(active.exam.uri, pending, folder) }
                    .onSuccess { onCopied(active, it, pending) }
                    .onFailure { error -> runOnUiThread {
                        active.choosingFolder = false
                        if (active == session) showStatus(t(R.string.copy_failed, message(error)))
                    } }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
        files = ExamFiles(this)
        updateAppearance(appearance.getBoolean("english", false), appearance.getBoolean("night", false))
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (confirmingExit || quitting) return
                if (drawer?.visibility == View.VISIBLE) {
                    toggleDrawer?.invoke(false)
                } else if (session != null || currentUri != null) {
                    confirmLeaveExam()
                } else {
                    confirmQuitApp()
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

    private fun confirmLeaveExam() {
        val active = session ?: return
        val view = paper
        if (view == null) {
            leaveExam()
            return
        }
        confirm(
            t(R.string.exit_confirm_title),
            t(if (view.hasUnsavedChanges) R.string.exit_confirm_message else R.string.exit_exam_confirm),
            confirmLabel = t(R.string.save_and_leave), dismissLabel = t(R.string.leave_without_saving),
            cancelLabel = t(R.string.cancel),
            onConfirm = {
                saveInk(active, view.ink, view.readingPosition().page, afterSave = ::leaveExam)
            },
            onDismiss = { leaveExam() }
        )
    }

    private fun leaveExam() {
        generation++
        closeExam()
        showRecent()
    }

    private fun confirmQuitApp() {
        val active = session
        val view = paper
        if (active == null || view == null || !view.hasUnsavedChanges) {
            quitApp()
            return
        }
        confirm(
            t(R.string.exit_confirm_title), t(R.string.exit_app_confirm),
            confirmLabel = t(R.string.save_and_quit), dismissLabel = t(R.string.quit_without_saving),
            cancelLabel = t(R.string.cancel),
            onConfirm = {
                saveInk(active, view.ink, view.readingPosition().page, afterSave = ::quitApp)
            },
            onDismiss = { quitApp() }
        )
    }

    private fun quitApp() {
        quitting = true
        finish()
    }

    private fun confirm(
        title: String, message: String, confirmLabel: String, dismissLabel: String, cancelLabel: String,
        onConfirm: () -> Unit, onDismiss: () -> Unit
    ) {
        if (confirmingExit) return
        confirmingExit = true
        var handled = false
        dialogBuilder()
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(confirmLabel) { _, _ ->
                handled = true
                confirmingExit = false
                onConfirm()
            }
            .setNegativeButton(dismissLabel) { _, _ ->
                handled = true
                confirmingExit = false
                onDismiss()
            }
            .setNeutralButton(cancelLabel, null)
            .setOnCancelListener { confirmingExit = false }
            .setOnDismissListener { if (!handled) confirmingExit = false }
            .show()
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
        root.setBackgroundColor(homeColor)
        root.addView(LinearLayout(ui).apply {
            addView(button(t(R.string.browse_pdf)) { browsePdf() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(button(t(R.string.settings)) { settings() }, LinearLayout.LayoutParams(0, -2, 1f))
        })
        root.addView(title(t(R.string.recent)))
        val list = ListView(ui).apply {
            setPadding(dp(18), 0, dp(18), dp(18))
            dividerHeight = dp(8)
        }
        val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale)
        val adapter = object : CursorAdapter(ui, null, 0) {
            override fun newView(context: Context, cursor: Cursor, parent: ViewGroup): View =
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    setBackgroundColor(surfaceColor)
                    addView(label("").apply { setTypeface(typeface, Typeface.BOLD) })
                    addView(label("").apply { textSize = 13f })
                }

            override fun bindView(view: View, context: Context, cursor: Cursor) {
                val exam = files.recentItem(cursor)
                val card = view as LinearLayout
                (card.getChildAt(0) as TextView).text = exam.name
                val time = dateFormat.format(Date(exam.date))
                (card.getChildAt(1) as TextView).text = t(R.string.recent_detail, exam.page + 1, time)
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
                        val empty = label(t(R.string.pick_to_start))
                        root.addView(empty)
                        list.emptyView = empty
                    }
                }.onFailure { showStatus(t(R.string.recent_failed, message(it))) }
            }
        }
    }

    private fun open(uri: Uri, offerCopy: Boolean = true, fromRecent: Boolean = false) {
        val request = ++generation
        closeExam()
        currentUri = uri
        root.removeAllViews()
        root.addView(title(t(R.string.opening)))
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
                        else dialogBuilder()
                            .setTitle(t(R.string.copy_found))
                            .setPositiveButton(t(R.string.continue_exam)) { _, _ -> open(previousCopy, false, fromRecent) }
                            .setNegativeButton(t(R.string.open_original)) { _, _ -> showPaper(active) }
                            .setOnCancelListener { showPaper(active) }
                            .show()
                    }
                }
            }.onFailure { error ->
                runOnUiThread {
                    if (request == generation && !isDestroyed) {
                        showRecent()
                        val dialog = dialogBuilder().setTitle(t(R.string.open_failed))
                            .setMessage(message(error))
                        if (fromRecent) {
                            dialog.setPositiveButton(t(R.string.pick_again)) { _, _ -> browsePdf() }
                                .setNegativeButton(t(R.string.cancel), null)
                        } else dialog.setPositiveButton(t(R.string.ok), null)
                        dialog.show()
                    }
                }
            }
        }
    }

    private fun showPaper(active: Session, existing: PaperView? = null) {
        WindowCompat.getInsetsController(window, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.statusBars())
        }
        val expanded = drawer?.visibility == View.VISIBLE
        if (existing != null) (existing.parent as? ViewGroup)?.removeView(existing)
        root.removeAllViews()
        root.setBackgroundColor(surfaceColor)
        val view = existing ?: PaperView(
            this, active.exam.pdf.sizes, active.preferences,
            bitmap = { page, width -> image(active, page, width) },
            navigated = { position ->
                active.preferences = active.preferences.copy(position = position)
                val preferences = active.preferences
                io.execute { files.remember(active.exam.id, preferences) }
            }
        )
        paper = view
        if (existing == null) view.startInk(active.exam.pdf.ink)
        view.setNightMode(night)
        view.contentDescription = t(R.string.paper_description)
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(button(t(R.string.back), color = backColor) { confirmLeaveExam() })
        header.addView(title(active.targetName).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(button(t(R.string.settings)) { settings(active, view) })
        val surface = FrameLayout(this)
        root.addView(surface, LinearLayout.LayoutParams(-1, -1))
        surface.addView(view, FrameLayout.LayoutParams(-1, -1))
        val overlay = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        surface.addView(overlay, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surfaceColor)
            isClickable = true
            visibility = View.GONE
        }
        drawer = panel
        panel.addView(header)
        header.addView(button(t(R.string.save)) {
            saveInk(active, view.ink, view.readingPosition().page)
        })

        val tools = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val pen = button("") {}
        val eraser = button("") {}
        val quickTool = button("") {}
        fun selectTool(useEraser: Boolean) {
            view.eraser = useEraser
            quickTool.text = t(if (useEraser) R.string.eraser else R.string.pen)
            pen.text = t(R.string.pen) + if (view.eraser) "" else " ✓"
            eraser.text = t(R.string.eraser) + if (view.eraser) " ✓" else ""
        }
        selectTool(view.eraser)
        quickTool.setOnClickListener { selectTool(!view.eraser) }
        pen.setOnClickListener { selectTool(false) }
        eraser.setOnClickListener { selectTool(true) }
        tools.addView(pen)
        tools.addView(eraser)
        tools.addView(button(t(R.string.color)) { chooseColor(view) })
        tools.addView(button(t(R.string.width)) { chooseWidth(view) })
        tools.addView(button(t(R.string.undo)) { view.undo() })
        tools.addView(button(t(R.string.redo)) { view.redo() })
        panel.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tools)
        })
        val handle = button(t(R.string.tools)) {}
        val corners = FrameLayout(this)
        corners.addView(handle, FrameLayout.LayoutParams(-2, dp(40), Gravity.LEFT))
        corners.addView(quickTool, FrameLayout.LayoutParams(-2, dp(40), Gravity.RIGHT))
        overlay.addView(corners)
        overlay.addView(panel)
        fun expand(open: Boolean) {
            panel.visibility = if (open) View.VISIBLE else View.GONE
            handle.text = if (open) t(R.string.collapse) else t(R.string.tools)
        }
        toggleDrawer = ::expand
        expand(expanded)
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
                        }.onFailure { showStatus(t(R.string.render_failed, page + 1, message(it))) }
                    }
                }
            }
        }
        return active.cache.snapshot().entries.lastOrNull { it.key.first == page }?.value
    }

    private fun chooseColor(view: PaperView) {
        val names = arrayOf(t(R.string.blue), t(R.string.black), t(R.string.red), t(R.string.green), t(R.string.purple))
        val colors = intArrayOf(0xFF1247AB.toInt(), Color.BLACK, 0xFFD52A30.toInt(), 0xFF197442.toInt(), 0xFF7438A5.toInt())
        dialogBuilder().setTitle(t(R.string.ink_color))
            .setSingleChoiceItems(names, colors.indexOf(view.penColor)) { dialog, index ->
                view.penColor = colors[index]
                dialog.dismiss()
            }.setNegativeButton(t(R.string.cancel), null).show()
    }

    private fun chooseWidth(view: PaperView) {
        val widths = floatArrayOf(0.002f, 0.004f, 0.007f, 0.010f)
        dialogBuilder().setTitle(t(R.string.ink_width))
            .setSingleChoiceItems(arrayOf(t(R.string.thin), t(R.string.medium), t(R.string.thick), t(R.string.extra_thick)), widths.indexOfFirst { it == view.penWidth }) { dialog, index ->
                view.penWidth = widths[index]
                dialog.dismiss()
            }.setNegativeButton(t(R.string.cancel), null).show()
    }

    private fun saveInk(
        active: Session, ink: Ink, page: Int, afterSave: (() -> Unit)? = null
    ) {
        if (active.choosingFolder) {
            afterSave?.let { showStatus(t(R.string.save_failed, t(R.string.folder_required))) }
            return
        }
        active.savingInk = ink
        active.exitAfterSave = afterSave
        io.execute {
            active.editingPage = page
            val pending = try {
                files.stage(active.exam, ink)
            } catch (error: Exception) {
                runOnUiThread {
                    if (active == session && !isDestroyed) {
                        active.cancelPendingExit()
                        showStatus(if (afterSave != null) t(R.string.save_failed, message(error))
                            else t(R.string.stage_failed, message(error)))
                    }
                }
                return@execute
            }
            files.markEdited(active.exam.id, active.targetName, page, active.target)
            if (active.folderNeeded) {
                runOnUiThread { if (active == session && !isDestroyed) requestFolder(active) }
                return@execute
            }

            val original = active.previous.takeIf(File::exists) ?: active.exam.source
            val written = runCatching { files.overwrite(active.target, pending, original) }
            if (written.isFailure) {
                runCatching { files.copyTarget(active.exam.uri, pending) }
                    .onSuccess { onCopied(active, it, pending) }
                    .onFailure { error ->
                        active.folderNeeded = true
                        runOnUiThread {
                            if (active == session && !isDestroyed) {
                                active.cancelPendingExit()
                                if (afterSave != null) showStatus(t(R.string.save_failed, message(error)))
                                requestFolder(active)
                            }
                        }
                    }
                return@execute
            }
            completeSave(active, pending)
            finishSave(active, ink)
        }
    }

    private fun finishSave(active: Session, ink: Ink) {
        runOnUiThread {
            if (active == session && !isDestroyed) {
                paper?.markSaved(ink)
                val exit = active.exitAfterSave
                active.exitAfterSave = null
                exit?.invoke()
            }
        }
    }

    private fun requestFolder(active: Session) {
        if (active.choosingFolder) return
        active.choosingFolder = true
        dialogBuilder()
            .setTitle(t(R.string.folder_required))
            .setMessage(t(R.string.folder_reason))
            .setNegativeButton(t(R.string.later)) { _, _ ->
                active.choosingFolder = false
                active.cancelPendingExit()
            }
            .setPositiveButton(t(R.string.choose_folder)) { _, _ ->
                folderRequest = active
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                )
                val parent = files.originalParent(active.exam.uri)
                if (parent != null) intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI, parent)
                pickFolder.launch(intent)
            }.setOnCancelListener {
                active.choosingFolder = false
                active.cancelPendingExit()
            }.show()
    }

    private fun onCopied(active: Session, uri: Uri, pending: File) {
        files.retain(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        files.rememberCopy(active.exam, uri)
        active.target = uri
        active.targetName = files.displayName(uri)
        active.folderNeeded = false
        files.markEdited(active.exam.id, active.targetName, active.editingPage, active.target)
        completeSave(active, pending)
        finishSave(active, active.savingInk ?: paper?.ink ?: emptyMap())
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
        WindowCompat.getInsetsController(window, root).apply {
            show(WindowInsetsCompat.Type.statusBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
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

    private fun updateAppearance(english: Boolean, dark: Boolean) {
        locale = if (english) Locale.ENGLISH else Locale.SIMPLIFIED_CHINESE
        night = dark
        val config = Configuration().apply { setLocale(this@MainActivity.locale) }
        val localized = createConfigurationContext(config)
        val theme = if (dark) R.style.Theme_Converter_Night else R.style.Theme_MyApplication
        ui = ContextThemeWrapper(localized, theme)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    private fun settings(active: Session? = null, view: PaperView? = null) {
        val options = LinearLayout(ui).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        fun choices(heading: Int, first: String, second: String, useSecond: Boolean): Pair<RadioGroup, Int> {
            options.addView(label(t(heading)).apply { setTypeface(typeface, Typeface.BOLD) })
            val group = RadioGroup(ui)
            val firstButton = RadioButton(ui).apply { id = View.generateViewId(); text = first }
            val secondButton = RadioButton(ui).apply { id = View.generateViewId(); text = second }
            group.addView(firstButton)
            group.addView(secondButton)
            group.check(if (useSecond) secondButton.id else firstButton.id)
            options.addView(group)
            return group to secondButton.id
        }
        val (languages, englishId) = choices(R.string.language, "中文", "English", locale == Locale.ENGLISH)
        val (tones, nightId) = choices(R.string.tone, t(R.string.day), t(R.string.night), night)
        val landscape = CheckBox(ui).apply {
            text = t(R.string.landscape)
            isChecked = active?.preferences?.landscape == true
        }
        val horizontal = CheckBox(ui).apply {
            text = t(R.string.horizontal)
            isChecked = active?.preferences?.horizontal == true
        }
        val dialog = dialogBuilder()
            .setTitle(t(R.string.settings))
            .setView(android.widget.ScrollView(ui).apply { addView(options) })
            .setNegativeButton(t(R.string.cancel), null)
            .setPositiveButton(t(R.string.ok)) { _, _ ->
                if (active != null && view != null) {
                    active.preferences = active.preferences.copy(
                        landscape = landscape.isChecked, horizontal = horizontal.isChecked
                    )
                    view.useHorizontal(active.preferences.horizontal)
                    val preferences = active.preferences
                    io.execute { files.remember(active.exam.id, preferences) }
                    orient(preferences)
                }
                val english = languages.checkedRadioButtonId == englishId
                val dark = tones.checkedRadioButtonId == nightId
                if (english != (locale == Locale.ENGLISH) || dark != night) {
                    appearance.edit().putBoolean("english", english).putBoolean("night", dark).apply()
                    updateAppearance(english, dark)
                    if (active != null && view != null) showPaper(active, view) else showRecent()
                }
            }
        if (active != null && view != null) {
            options.addView(label(t(R.string.current_exam)).apply { setTypeface(typeface, Typeface.BOLD) })
            options.addView(landscape)
            options.addView(horizontal)
            dialog.setNeutralButton(t(R.string.clear_ink)) { _, _ ->
                dialogBuilder().setTitle(t(R.string.clear_confirm))
                    .setNegativeButton(t(R.string.cancel), null)
                    .setPositiveButton(t(R.string.clear)) { _, _ -> view.clear() }
                    .show()
            }
        }
        dialog.show()
    }

    private fun dialogBuilder(): AlertDialog.Builder {
        val theme = TypedValue()
        ui.theme.resolveAttribute(android.R.attr.alertDialogTheme, theme, true)
        // Dialog windows need the Activity's window token, even with a different theme.
        return AlertDialog.Builder(this, theme.resourceId)
    }

    private fun t(id: Int, vararg args: Any): String = ui.getString(id, *args)

    private fun orient(preferences: ExamPreferences) {
        requestedOrientation = if (preferences.landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
    }

    private fun showStatus(message: String) {
        if (!isDestroyed && !isFinishing) dialogBuilder()
            .setMessage(message).setPositiveButton(t(R.string.ok), null).show()
    }
    private fun message(error: Throwable) =
        if (error is ExamFileException) t(error.textId) else error.localizedMessage ?: t(R.string.retry)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun title(value: String) = label(value).apply {
        textSize = 19f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun label(value: String) = TextView(ui).apply {
        text = value
        textSize = 15f
        setTextColor(this@MainActivity.textColor)
        layoutParams = ViewGroup.LayoutParams(-1, -2)
    }

    private fun button(value: String, color: Int? = null, action: () -> Unit) = Button(ui).apply {
        text = value
        setTextColor(if (color != null) Color.WHITE else this@MainActivity.textColor)
        backgroundTintList = ColorStateList.valueOf(color ?: if (night) 0xFF354657.toInt() else 0xFFE1EAF3.toInt())
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(9), 0, dp(9), 0)
        setOnClickListener { action() }
    }
}
