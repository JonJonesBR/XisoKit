package io.github.jonjonesbr.xisokit.storage

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import java.io.OutputStream

/** Destino aberto para gravação, sempre a partir do zero. */
class DocumentOutput(
    private val pfd: ParcelFileDescriptor,
) : OutputStream() {

    private val stream = ParcelFileDescriptor.AutoCloseOutputStream(pfd)
    private val isRegularFile = OsConstants.S_ISREG(Os.fstat(pfd.fileDescriptor).st_mode)

    init {
        // Sem isto, gravar por cima de um arquivo maior deixaria a sobra dele no fim da imagem.
        if (isRegularFile) Os.ftruncate(pfd.fileDescriptor, 0)
    }

    /** Espera os dados chegarem ao disco: só depois disso a gravação está mesmo concluída. */
    fun sync() {
        if (!isRegularFile) return
        try {
            Os.fsync(pfd.fileDescriptor)
        } catch (e: ErrnoException) {
            // Há sistemas de arquivos que não sabem sincronizar; isso não é erro de gravação.
            if (e.errno != OsConstants.EINVAL && e.errno != OsConstants.ENOTSUP && e.errno != OsConstants.ENOSYS) throw IOException(e)
        }
    }

    override fun write(b: Int) = stream.write(b)
    override fun write(b: ByteArray, off: Int, len: Int) = stream.write(b, off, len)
    override fun flush() = stream.flush()
    override fun close() = stream.close()
}
