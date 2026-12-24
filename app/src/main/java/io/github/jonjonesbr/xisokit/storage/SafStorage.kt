package io.github.jonjonesbr.xisokit.storage

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import io.github.jonjonesbr.xisokit.core.ChannelImageSource
import io.github.jonjonesbr.xisokit.core.ImageSource
import io.github.jonjonesbr.xisokit.core.ProblemKind
import io.github.jonjonesbr.xisokit.core.XisoException
import io.github.jonjonesbr.xisokit.core.XisoNode
import io.github.jonjonesbr.xisokit.core.sameContent
import java.io.FileDescriptor
import java.io.InputStream
import java.text.Normalizer
import java.util.concurrent.CancellationException

/** Um arquivo da pasta do jogo, para o app nunca gravar por cima dele. */
class SourceFile(val uri: Uri, val name: String, val size: Long)

class FolderScan(
    val name: String,
    val root: XisoNode,
    val files: Int,
    val dirs: Int,
    val bytes: Long,
    val xbeUri: Uri?,
    val skippedHidden: Int,
    val sources: List<SourceFile>,
)

/** Acesso a pastas e arquivos pelo seletor do Android (Storage Access Framework). */
class SafStorage(
    private val resolver: ContentResolver,
    private val freeBytes: (FileDescriptor) -> Long? = ::freeBytesOf,
) {

    fun scanFolder(treeUri: Uri, isCancelled: () -> Boolean): FolderScan {
        val rootId = DocumentsContract.getTreeDocumentId(treeUri)
        val name = displayName(DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId)) ?: "game"
        val root = XisoNode.directory("")
        var files = 0
        var dirs = 0
        var bytes = 0L
        var xbe: Uri? = null
        var hidden = 0
        val sources = ArrayList<SourceFile>()

        fun walk(docId: String, node: XisoNode, depth: Int) {
            if (isCancelled()) throw CancellationException("Cancelled")
            if (depth > 64) throw XisoException(ProblemKind.TOO_DEEP, name)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val cursor = resolver.query(childrenUri, PROJECTION, null, null, null)
                ?: throw XisoException(ProblemKind.CANNOT_LIST_FOLDER)
            val subdirs = ArrayList<Pair<String, XisoNode>>()
            cursor.use { c ->
                // Pelo nome da coluna: há provedores que devolvem todas, em outra ordem.
                val idColumn = c.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
                val nameColumn = c.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
                val typeColumn = c.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
                val sizeColumn = c.getColumnIndex(Document.COLUMN_SIZE)
                while (c.moveToNext()) {
                    if (isCancelled()) throw CancellationException("Cancelled")
                    val id = c.getString(idColumn) ?: continue
                    // Pastas copiadas de um Mac trazem o acento separado da letra, que o Xbox não representa.
                    val childName = Normalizer.normalize(c.getString(nameColumn) ?: continue, Normalizer.Form.NFC)
                    if (childName.startsWith(".")) {
                        hidden++
                        continue
                    }
                    val mime = c.getString(typeColumn)
                    if (mime == Document.MIME_TYPE_DIR) {
                        val dir = XisoNode.directory(childName)
                        node.children.add(dir)
                        subdirs.add(id to dir)
                        dirs++
                    } else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                        // Alguns provedores não informam o tamanho; sem ele o arquivo sairia vazio.
                        val size = if (sizeColumn >= 0 && !c.isNull(sizeColumn)) c.getLong(sizeColumn) else -1L
                        val realSize = if (size >= 0) size else lengthOf(uri)
                        if (realSize < 0) throw XisoException(ProblemKind.UNKNOWN_SIZE, childName)
                        node.children.add(XisoNode.file(childName, realSize) { openInput(uri) })
                        sources.add(SourceFile(uri, childName, realSize))
                        files++
                        bytes += realSize
                        if (depth == 0 && childName.equals("default.xbe", ignoreCase = true)) xbe = uri
                    }
                }
            }
            for ((id, dir) in subdirs) walk(id, dir, depth + 1)
        }

        walk(rootId, root, 0)
        return FolderScan(name, root, files, dirs, bytes, xbe, hidden, sources)
    }

    fun openInput(uri: Uri): InputStream =
        resolver.openInputStream(uri) ?: throw XisoException(ProblemKind.CANNOT_OPEN_FILE)

    /**
     * Recusa a gravação que não cabe, antes de mexer no destino. O arquivo que vai ser sobrescrito
     * devolve o espaço dele. Sem como medir (nuvem, por exemplo), segue em frente.
     */
    fun requireSpace(uri: Uri, needed: Long) {
        val free = try {
            resolver.openFileDescriptor(uri, "r")?.use { pfd ->
                freeBytes(pfd.fileDescriptor)?.plus(pfd.statSize.coerceAtLeast(0))
            }
        } catch (e: Exception) {
            null
        } ?: return
        if (free < needed) throw XisoException(ProblemKind.NO_SPACE, "$needed", "$free")
    }

    /** Abre o destino para gravar do zero. Alguns provedores não conhecem o modo que já esvazia o arquivo. */
    fun openOutput(uri: Uri): DocumentOutput {
        val pfd = openForWriting(uri, "wt") ?: openForWriting(uri, "w")
            ?: throw XisoException(ProblemKind.CANNOT_WRITE_DESTINATION)
        try {
            return DocumentOutput(pfd)
        } catch (e: Throwable) {
            pfd.close()
            throw e
        }
    }

    private fun openForWriting(uri: Uri, mode: String): ParcelFileDescriptor? = try {
        resolver.openFileDescriptor(uri, mode)
    } catch (e: Exception) {
        null
    }

    fun openImage(uri: Uri): ImageSource {
        val pfd = resolver.openFileDescriptor(uri, "r") ?: throw XisoException(ProblemKind.CANNOT_OPEN_FILE)
        // AutoCloseInputStream fecha o descritor uma única vez, junto com o stream.
        val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        return ChannelImageSource(stream.channel, stream)
    }

    /** Tamanho informado pelo provedor, ou -1 quando ele não sabe. */
    private fun lengthOf(uri: Uri): Long {
        try {
            resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length >= 0) return afd.length
            }
        } catch (e: Exception) {
            // Tenta pelo descritor abaixo.
        }
        return try {
            resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    /**
     * Guarda a permissão escolhida no seletor enquanto a tarefa precisa dela. Sem isto, o Android a
     * retira quando a tela é fechada, e a gravação em segundo plano pararia no meio.
     */
    fun keepAccess(uri: Uri, write: Boolean) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        try {
            resolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            // Arquivos recebidos por "Abrir com" não têm permissão que possa ser guardada.
        }
    }

    /** Devolve as permissões guardadas, menos as que ainda estão em uso. */
    fun releaseAccessExcept(inUse: List<Uri>) {
        for (kept in resolver.persistedUriPermissions) {
            if (kept.uri in inUse) continue
            val flags = (if (kept.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (kept.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            try {
                resolver.releasePersistableUriPermission(kept.uri, flags)
            } catch (e: SecurityException) {
                // Já não existe mais.
            }
        }
    }

    /** Diz se duas URIs apontam para o mesmo documento (o seletor pode devolver URIs diferentes). */
    fun sameDocument(a: Uri, b: Uri): Boolean = try {
        a.authority == b.authority && DocumentsContract.getDocumentId(a) == DocumentsContract.getDocumentId(b)
    } catch (e: Exception) {
        a == b
    }

    /**
     * Diz se o destino é o próprio arquivo de origem. O mesmo arquivo tem URIs diferentes conforme o
     * atalho do seletor (Downloads, Recentes, memória do aparelho), então o conteúdo também conta.
     */
    fun isSameFile(source: Uri, output: Uri): Boolean {
        if (sameDocument(source, output)) return true
        return try {
            openImage(output).use { b -> b.length > 0 && openImage(source).use { a -> sameContent(a, b) } }
        } catch (e: Exception) {
            false
        }
    }

    /** Arquivo da pasta do jogo que seria sobrescrito pelo destino escolhido, ou null. */
    fun findOverwritten(sources: List<SourceFile>, output: Uri): SourceFile? {
        sources.firstOrNull { sameDocument(it.uri, output) }?.let { return it }
        val size = sizeOf(output)
        if (size <= 0) return null
        return sources.firstOrNull { it.size == size && isSameFile(it.uri, output) }
    }

    /** Tamanho real do documento, ou -1 se não der para saber. */
    private fun sizeOf(uri: Uri): Long = try {
        resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
    } catch (e: Exception) {
        -1L
    }

    /** True só quando dá para ter certeza de que o arquivo está vazio. */
    fun isEmptyFile(uri: Uri): Boolean = sizeOf(uri) == 0L

    /** True só quando dá para ter certeza de que a pasta está vazia. */
    fun isEmptyFolder(folder: Uri): Boolean = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getDocumentId(folder))
        resolver.query(children, PROJECTION, null, null, null)?.use { it.count == 0 } ?: false
    } catch (e: Exception) {
        false
    }

    /** Nome que o documento recebeu de verdade: o Android troca caracteres que o destino não aceita. */
    fun createdName(uri: Uri, requested: String): String {
        // Na maioria dos provedores o id termina com o nome; isso evita uma consulta por arquivo.
        if (DocumentsContract.getDocumentId(uri).endsWith("/$requested")) return requested
        return displayName(uri) ?: requested
    }

    fun displayName(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val column = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && c.moveToFirst()) c.getString(column) else null
        }
    } catch (e: Exception) {
        null
    }

    /** Apaga um documento (ou uma pasta, com o conteúdo). False se o provedor não permitir. */
    fun delete(uri: Uri): Boolean = try {
        DocumentsContract.deleteDocument(resolver, uri)
    } catch (e: Exception) {
        // Sem permissão para apagar: quem chamou decide o que avisar.
        false
    }

    fun treeRoot(treeUri: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))

    fun createDirectory(parent: Uri, name: String): Uri =
        DocumentsContract.createDocument(resolver, parent, Document.MIME_TYPE_DIR, name)
            ?: throw XisoException(ProblemKind.CANNOT_CREATE, name)

    fun createFile(parent: Uri, name: String): Uri =
        DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
            ?: throw XisoException(ProblemKind.CANNOT_CREATE, name)

    companion object {
        /** Espaço livre onde o arquivo está, ou null se o provedor não for um disco de verdade. */
        fun freeBytesOf(fd: FileDescriptor): Long? = try {
            val stat = Os.fstatvfs(fd)
            if (stat.f_blocks > 0) stat.f_bavail * stat.f_frsize else null
        } catch (e: ErrnoException) {
            null
        }

        private val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
        )

        /** Faz o seletor abrir já na pasta Download. */
        val DOWNLOAD_URI: Uri = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Download",
        )
    }
}
