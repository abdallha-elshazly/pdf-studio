package app.pdfstudio.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class Storage @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val dao: FileDao,
) {
    val workDir: File get() = File(ctx.cacheDir, "work").apply { mkdirs() }

    fun name(uri: Uri): String {
        if (uri.scheme == "file") return File(uri.path ?: "").name
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "document.pdf"
    }

    fun size(uri: Uri): Long {
        if (uri.scheme == "file") return File(uri.path ?: "").length()
        return runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
            }
        }.getOrNull() ?: 0L
    }

    /** Copies the source into private cache so PdfBox/PdfRenderer can use a seekable file. */
    fun copyToCache(uri: Uri): File {
        val f = File.createTempFile("src", ".pdf", workDir)
        val input = ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("Cannot open file")
        input.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        return f
    }

    fun baseName(display: String): String =
        display.removeSuffix(".pdf").removeSuffix(".PDF").replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "document" }

    /** Writes a NEW file (never overwrites the original) into Downloads/ElshazlyPdf and records it. */
    suspend fun saveCopy(baseName: String, suffix: String, write: (OutputStream) -> Unit): SavedFile {
        val fileName = baseName(baseName) + suffix + ".pdf"
        val saved: SavedFile
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = ctx.contentResolver
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ElshazlyPdf")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                ?: throw java.io.IOException("Cannot create output file")
            try {
                resolver.openOutputStream(uri)!!.use { write(it) }
            } catch (e: Throwable) {
                resolver.delete(uri, null, null)
                throw e
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            saved = SavedFile(uri.toString(), name(uri).ifBlank { fileName }, System.currentTimeMillis(), size(uri))
        } else {
            val dir = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "ElshazlyPdf").apply { mkdirs() }
            var f = File(dir, fileName)
            var n = 1
            while (f.exists()) f = File(dir, fileName.removeSuffix(".pdf") + " (${n++}).pdf")
            f.outputStream().use { write(it) }
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
            saved = SavedFile(uri.toString(), f.name, System.currentTimeMillis(), f.length())
        }
        dao.insertSaved(saved)
        return saved
    }
}

fun formatSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(java.util.Locale.US, "%.0f KB", kb)
    return String.format(java.util.Locale.US, "%.2f MB", kb / 1024.0)
}
