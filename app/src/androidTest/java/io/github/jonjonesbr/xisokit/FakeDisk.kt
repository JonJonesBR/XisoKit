package io.github.jonjonesbr.xisokit

import android.Manifest
import android.content.ContentResolver
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Provedor de documentos sobre uma pasta temporária, com os defeitos que provedores de verdade têm.
 * As consultas devolvem todas as colunas, sem respeitar a ordem pedida, como alguns fazem.
 * Os testes falam direto com ele, sem passar pelo seletor do sistema.
 */
class FakeDisk(context: Context) : DocumentsProvider() {

    val root: File = File(context.cacheDir, "disco-${System.nanoTime()}").apply { mkdirs() }

    /** O provedor recusa o modo que esvazia o arquivo ao abrir. */
    var rejectsTruncate = false

    /** O provedor não deixa gravar. */
    var readOnly = false

    /** Criar uma pasta que já existe devolve a que está lá, em vez de criar outra com nome novo. */
    var reusesFolders = false

    /** Nome de uma pasta cujo conteúdo o provedor não consegue listar. */
    var unlistable: String? = null

    /** Chamado antes de abrir cada arquivo; os testes usam para segurar uma tarefa no meio. */
    var beforeOpen: (name: String) -> Unit = {}

    /** O provedor não deixa apagar. */
    var refusesDelete = false

    val resolver: ContentResolver
    val tree: Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT_ID)

    init {
        attachInfo(
            context,
            ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = Manifest.permission.MANAGE_DOCUMENTS
                writePermission = Manifest.permission.MANAGE_DOCUMENTS
            },
        )
        resolver = ContentResolver.wrap(this)
    }

    /** URI do arquivo; com alias, o mesmo arquivo aparece com outro id, como nos atalhos do seletor. */
    fun uri(path: String, alias: Boolean = false): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, "$ROOT_ID/" + (if (alias) ALIAS else "") + path)

    fun treeOf(path: String): Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "$ROOT_ID/$path")

    fun file(path: String) = File(root, path)

    /** Arquivo vazio que o seletor "Salvar em" cria antes de devolver a URI. */
    fun newOutput(name: String): Uri {
        file(name).createNewFile()
        return uri(name)
    }

    private fun fileOf(id: String): File = File(root, id.removePrefix(ROOT_ID).removePrefix("/").removePrefix(ALIAS))
    private fun idOf(file: File): String = "$ROOT_ID/" + file.relativeTo(root).path

    override fun onCreate(): Boolean = true
    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(arrayOf("root_id"))
    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean = true

    private fun MatrixCursor.addFile(id: String, file: File) {
        newRow()
            .add(Document.COLUMN_DOCUMENT_ID, id)
            .add(Document.COLUMN_DISPLAY_NAME, file.name)
            .add(Document.COLUMN_MIME_TYPE, if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream")
            .add(Document.COLUMN_SIZE, if (file.isDirectory) null else file.length())
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val file = fileOf(documentId)
        if (!file.exists()) throw FileNotFoundException(documentId)
        return MatrixCursor(COLUMNS).apply { addFile(documentId, file) }
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val folder = fileOf(parentDocumentId)
        if (folder.name == unlistable) throw FileNotFoundException("Não lista")
        return MatrixCursor(COLUMNS).apply { folder.listFiles().orEmpty().sorted().forEach { addFile(idOf(it), it) } }
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        beforeOpen(fileOf(documentId).name)
        if (mode != "r") {
            if (readOnly) throw FileNotFoundException("Só leitura")
            if (rejectsTruncate && mode.contains('t')) throw IllegalArgumentException("Modo desconhecido: $mode")
        }
        // Como os provedores antigos: "w" grava por cima sem esvaziar.
        val flags = when (mode) {
            "r" -> ParcelFileDescriptor.MODE_READ_ONLY
            "w" -> ParcelFileDescriptor.MODE_WRITE_ONLY
            else -> ParcelFileDescriptor.parseMode(mode)
        }
        return ParcelFileDescriptor.open(fileOf(documentId), flags)
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val parent = fileOf(parentDocumentId)
        val name = displayName.replace(':', '_')
        val isDir = mimeType == Document.MIME_TYPE_DIR
        var file = File(parent, name)
        var n = 1
        while (file.exists() && !(isDir && reusesFolders)) file = File(parent, "$name ($n)").also { n++ }
        if (isDir) file.mkdirs() else file.createNewFile()
        return idOf(file)
    }

    override fun deleteDocument(documentId: String) {
        if (refusesDelete) throw UnsupportedOperationException("Não apaga")
        fileOf(documentId).deleteRecursively()
    }

    companion object {
        const val AUTHORITY = "io.github.jonjonesbr.xisokit.teste"
        private const val ROOT_ID = "disco:raiz"
        private const val ALIAS = "atalho~"
        private val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
        )
    }
}
