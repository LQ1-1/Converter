package com.example.myapplication

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.database.Cursor
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest

internal class ExamFileException(val textId: Int) : IOException()

data class ReadingPosition(val page: Int = 0, val offset: Float = 0f)

data class ExamPreferences(
    val landscape: Boolean = false, val horizontal: Boolean = false,
    val position: ReadingPosition = ReadingPosition()
)

data class RecentExam(val name: String, val page: Int, val date: Long, val uri: Uri?)
data class OpenExam(
    val uri: Uri, val name: String, val source: File, val id: String,
    val signature: String, val pdf: ExamPdf
)

class ExamFiles(context: Context) {
    private val resolver = context.contentResolver
    private val temporary = context.cacheDir
    private val recovery = File(context.filesDir, "pending").apply { mkdirs() }
    private val history = ExamHistory.get(context)

    fun open(uri: Uri): OpenExam {
        val file = File.createTempFile("exam-source-", ".pdf", temporary)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(
                resolver.openInputStream(uri) ?: throw ExamFileException(R.string.read_pdf_failed),
                digest
            ).use { input -> file.outputStream().use { input.copyTo(it) } }
            val originalPdf = ExamPdf.open(file)
            val signature = digest.digest().joinToString("") { "%02x".format(it) }
            val id = originalPdf.embeddedId?.takeIf { it.matches(Regex("[0-9a-f]{64}")) } ?: signature
            val pending = pending(id)
            val pdf = if (pending.exists() && copyFor(id, uri, signature) == null) {
                runCatching { ExamPdf.open(pending) }.getOrNull()?.also { originalPdf.close() } ?: originalPdf
            } else originalPdf
            return OpenExam(uri, displayName(uri), file, id, signature, pdf)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    fun pending(id: String) = File(recovery, "$id.pdf")

    fun stage(exam: OpenExam, ink: Ink): File {
        val candidate = File.createTempFile("exam-stage-", ".pdf", recovery)
        try {
            ExamPdf.write(exam.source, candidate, exam.id, ink)
            val pending = pending(exam.id)
            if (!candidate.renameTo(pending)) throw ExamFileException(R.string.local_stage_failed)
            return pending
        } finally {
            candidate.delete()
        }
    }

    fun overwrite(uri: Uri, pending: File, previous: File? = null) {
        val descriptor = resolver.openFileDescriptor(uri, "rw")
            ?: throw ExamFileException(R.string.write_pdf_failed)
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
            try {
                replaceContents(output, pending)
            } catch (error: IOException) {
                if (previous != null) {
                    runCatching { replaceContents(output, previous) }.onFailure { error.addSuppressed(it) }
                }
                throw error
            }
        }
    }

    private fun replaceContents(output: ParcelFileDescriptor.AutoCloseOutputStream, file: File) {
        output.channel.position(0)
        file.inputStream().use { it.copyTo(output) }
        output.channel.truncate(file.length())
        output.fd.sync()
    }

    fun copyTarget(source: Uri, pending: File, folder: Uri? = null): Uri {
        val sourceName = displayName(source)
        val stem = if (sourceName.endsWith(".pdf", true)) sourceName.dropLast(4) else sourceName
        if (folder == null && source.scheme == "file") {
            val directory = source.path?.let(::File)?.parentFile
                ?: throw ExamFileException(R.string.source_folder_failed)
            val target = generateSequence(0) { it + 1 }
                .map { File(directory, copyName(stem, it)) }.first { it.createNewFile() }
            try {
                pending.copyTo(target, overwrite = true)
                return Uri.fromFile(target)
            } catch (error: Exception) {
                target.delete()
                throw error
            }
        }
        val parent = if (folder != null)
            DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        else originalParent(source) ?: throw ExamFileException(R.string.source_folder_failed)
        val directoryId = DocumentsContract.getDocumentId(parent)
        val tree = folder ?: resolver.persistedUriPermissions.asSequence()
            .filter { it.isReadPermission && it.isWritePermission && it.uri.authority == parent.authority }
            .map { it.uri }.filter(DocumentsContract::isTreeUri).firstOrNull {
                val treeId = DocumentsContract.getTreeDocumentId(it)
                directoryId == treeId || directoryId.startsWith(treeId.trimEnd('/') +
                    if (treeId.endsWith(':')) "" else "/")
            }
        val children = if (tree != null) DocumentsContract.buildChildDocumentsUriUsingTree(tree, directoryId)
            else DocumentsContract.buildChildDocumentsUri(requireNotNull(parent.authority), directoryId)
        val names = mutableSetOf<String>()
        resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
            ?.use { cursor -> while (cursor.moveToNext()) names.add(cursor.getString(0).lowercase()) }
            ?: throw ExamFileException(R.string.read_folder_failed)
        val knownName = generateSequence(0) { it + 1 }
            .map { copyName(stem, it) }
            .first { it.lowercase() !in names }
        val writableParent = if (tree != null) DocumentsContract.buildDocumentUriUsingTree(tree, directoryId) else parent
        val target = DocumentsContract.createDocument(resolver, writableParent, "application/pdf", knownName)
            ?: throw ExamFileException(R.string.create_pdf_failed)
        try {
            overwrite(target, pending)
            return target
        } catch (error: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, target) }
            throw error
        }
    }

    private fun copyName(stem: String, number: Int): String =
        stem + "copy" + (if (number == 0) "" else number.toString()) + ".pdf"

    fun originalParent(uri: Uri): Uri? {
        if (uri.authority != "com.android.externalstorage.documents" ||
            !DocumentsContract.isDocumentUri(appContext, uri)) return null
        val id = DocumentsContract.getDocumentId(uri)
        val root = id.substringBefore(':')
        val path = id.substringAfter(':', "").substringBeforeLast('/', "")
        return DocumentsContract.buildDocumentUri(uri.authority!!, "$root:$path")
    }

    private val appContext = context.applicationContext

    fun displayName(uri: Uri): String = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Converter.pdf"

    fun retain(uri: Uri, flags: Int) {
        val mode = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (mode != 0) runCatching { resolver.takePersistableUriPermission(uri, mode) }
    }

    fun preferences(id: String): ExamPreferences {
        val data = history.entry(id)
        return ExamPreferences(data.optBoolean("landscape"), data.optBoolean("horizontal"),
            ReadingPosition(data.optInt("page"), data.optDouble("offset", 0.0).toFloat()))
    }

    @Synchronized
    fun remember(id: String, values: ExamPreferences) {
        history.edit(id) { entry ->
            entry.put("landscape", values.landscape).put("horizontal", values.horizontal)
                .put("page", values.position.page).put("offset", values.position.offset.toDouble())
        }
    }

    @Synchronized
    fun markEdited(id: String, name: String, page: Int, uri: Uri) {
        history.edit(id) { entry ->
            entry.put("date", System.currentTimeMillis())
                .put("name", name).put("editedPage", page).put("recentUri", uri.toString())
        }
    }

    @Synchronized
    fun rememberOpenedLocation(exam: OpenExam) {
        if (!history.entry(exam.id).has("date") || copyFor(exam) != null) return
        history.edit(exam.id) { it.put("recentUri", exam.uri.toString()).put("name", exam.name) }
    }

    fun recent(): Cursor = history.recent()

    fun recentItem(cursor: Cursor): RecentExam {
        val data = JSONObject(cursor.getString(cursor.getColumnIndexOrThrow("data")))
        val location = data.optString("recentUri").ifEmpty { data.optString("copy") }
        return RecentExam(data.getString("name"), data.optInt("editedPage"), data.getLong("date"),
            location.takeIf(String::isNotEmpty)?.let(Uri::parse))
    }

    fun copyFor(exam: OpenExam): Uri? = copyFor(exam.id, exam.uri, exam.signature)

    private fun copyFor(id: String, uri: Uri, signature: String): Uri? {
        val entry = history.entry(id)
        return entry.optString("copy").takeIf {
            it.isNotEmpty() && it != uri.toString() &&
                (entry.optString("copySource") == uri.toString() || entry.optString("rawSignature") == signature)
        }?.let(Uri::parse)
    }

    @Synchronized
    fun rememberCopy(exam: OpenExam, copy: Uri) {
        history.edit(exam.id) { entry ->
            entry.put("copySource", exam.uri.toString())
                .put("copy", copy.toString()).put("rawSignature", exam.signature)
        }
    }
}
