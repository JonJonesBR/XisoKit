package io.github.jonjonesbr.xisokit.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/** Acima disto o Android recusa o texto dentro do Intent, e o app fecharia. */
private const val MAX_INLINE_CHARS = 100_000

/** Pedido de compartilhamento da lista: como texto se for pequena, como arquivo .txt se for grande. */
fun shareListIntent(context: Context, name: String, subject: String, text: String): Intent {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, subject)
    if (text.length <= MAX_INLINE_CHARS) return send.putExtra(Intent.EXTRA_TEXT, text)

    // Só a última lista fica guardada, no cache do próprio app.
    val dir = File(context.cacheDir, "listas").apply {
        deleteRecursively()
        mkdirs()
    }
    val file = File(dir, safeFileName(name) + ".txt").apply { writeText(text) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.listas", file)
    send.clipData = ClipData.newRawUri(subject, uri)
    return send.putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
}
