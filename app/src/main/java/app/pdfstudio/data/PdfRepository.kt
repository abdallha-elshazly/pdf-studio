package app.pdfstudio.data

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.graphics.pdf.PdfRenderer
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class SearchHit(val page: Int, val snippet: String)

@Singleton
class PdfRepository @Inject constructor(private val storage: Storage) {

    private fun make(f: File): PdfSession {
        val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            return PdfSession(f, pfd, PdfRenderer(pfd))
        } catch (e: Throwable) {
            runCatching { pfd.close() }
            throw e
        }
    }

    /** Opens a rendering session. Password-protected files are decrypted into a private cache copy. */
    suspend fun open(uri: Uri, password: String?): PdfSession = withContext(Dispatchers.IO) {
        val f = storage.copyToCache(uri)
        try {
            make(f).also { it.loadSizes() }
        } catch (e: SecurityException) {
            if (password == null) {
                f.delete()
                throw NeedPasswordException()
            }
            val out = File.createTempFile("dec", ".pdf", storage.workDir)
            try {
                PDDocument.load(f, password, MemoryUsageSetting.setupTempFileOnly()).use {
                    it.isAllSecurityToBeRemoved = true
                    it.save(out)
                }
            } catch (e2: Exception) {
                out.delete(); f.delete()
                throw WrongPasswordException()
            }
            f.delete()
            make(out).also { it.loadSizes() }
        } catch (e: Throwable) {
            f.delete()
            throw e
        }
    }

    suspend fun pageCount(uri: Uri): Int = open(uri, null).use { it.pageCount }

    suspend fun extractText(session: PdfSession, progress: (Float) -> Unit): List<String> =
        withContext(Dispatchers.IO) {
            PDDocument.load(session.file, "", MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val n = doc.numberOfPages
                val stripper = PDFTextStripper()
                (1..n).map { p ->
                    stripper.startPage = p
                    stripper.endPage = p
                    progress(p / n.toFloat())
                    runCatching { stripper.getText(doc) }.getOrDefault("")
                }
            }
        }

    fun search(texts: List<String>, query: String): List<SearchHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val hits = mutableListOf<SearchHit>()
        texts.forEachIndexed { i, t ->
            val idx = t.indexOf(q, ignoreCase = true)
            if (idx >= 0) {
                val from = (idx - 30).coerceAtLeast(0)
                val to = (idx + q.length + 40).coerceAtMost(t.length)
                hits += SearchHit(i, t.substring(from, to).replace(Regex("\\s+"), " ").trim())
            }
        }
        return hits
    }
}

