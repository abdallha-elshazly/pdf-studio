package app.pdfstudio.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import androidx.annotation.StringRes

data class Msg(@StringRes val id: Int, val arg: String = "")

object Routes {
    fun enc(uri: String): String =
        Base64.encodeToString(uri.toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

    fun dec(s: String): String = String(Base64.decode(s, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP))
    const val VIEWER = "viewer/{u}"
    fun viewer(uri: String) = "viewer/${enc(uri)}"
    const val MERGE = "merge"
    const val SPLIT = "split"
    const val PAGES = "pages"
    const val COMPRESS = "compress"
    const val SIGN = "sign"
    const val PASSWORD = "password"
}

fun takePersistable(ctx: Context, uri: Uri) {
    runCatching {
        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

fun sharePdf(ctx: Context, uri: Uri) {
    val i = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(i, null))
}
