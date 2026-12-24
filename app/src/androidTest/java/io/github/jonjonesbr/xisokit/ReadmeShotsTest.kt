package io.github.jonjonesbr.xisokit

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jonjonesbr.xisokit.core.ImageLayout
import io.github.jonjonesbr.xisokit.core.Xdvdfs
import io.github.jonjonesbr.xisokit.core.XisoNode
import io.github.jonjonesbr.xisokit.core.XisoWriter
import io.github.jonjonesbr.xisokit.storage.Leftovers
import io.github.jonjonesbr.xisokit.storage.SafStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/** Fotografa a tela nos três idiomas, com um jogo inventado. As imagens dos READMEs saem daqui. */
class ReadmeShotsTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app: XisoKitApp = ApplicationProvider.getApplicationContext()

    /** Cabeçalho mínimo de um executável do Xbox, com nome e região. */
    private fun fakeExecutable(): ByteArray {
        val bytes = ByteArray(2_400_000)
        "XBEH".toByteArray().copyInto(bytes)
        Xdvdfs.put32(bytes, 0x104, 0x10000)
        Xdvdfs.put32(bytes, 0x118, 0x10400)
        val certificate = 0x400
        Xdvdfs.put32(bytes, certificate + 0x08, 0x584B0001)
        "Nova Racer".toByteArray(Charsets.UTF_16LE).copyInto(bytes, certificate + 0x0C)
        Xdvdfs.put32(bytes, certificate + 0xA0, 5)
        Xdvdfs.put32(bytes, certificate + 0xAC, 1)
        return bytes
    }

    /**
     * Imagem completa do disco com o mesmo conteúdo da pasta. Os trechos zerados viram buracos no
     * arquivo, então os 7 GB não ocupam espaço no emulador.
     */
    private fun writeFullDisc(file: File) {
        val root = XisoNode.directory("")
        root.children.add(XisoNode.file("default.xbe", fakeExecutable().size.toLong()) { fakeExecutable().inputStream() })
        val media = XisoNode.directory("media").also { root.children.add(it) }
        for (i in 1..240) media.children.add(XisoNode.file("track_$i.dat", 4000) { ByteArray(4000).inputStream() })
        for (i in 1..3) media.children.add(XisoNode.file("movie_$i.xmv", MOVIE_BYTES * i) { Zeros(MOVIE_BYTES * i) })
        RandomAccessFile(file, "rw").use { out ->
            var position = ImageLayout.XGD1.partitionOffset
            val sparse = object : OutputStream() {
                override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (!isZero(b, off, len)) {
                        out.seek(position)
                        out.write(b, off, len)
                    }
                    position += len
                }
            }
            XisoWriter.write(XisoWriter.plan(root), sparse) { _, _, _ -> true }
            out.setLength(7_825_162_240)
        }
    }

    private fun isZero(b: ByteArray, off: Int, len: Int): Boolean {
        for (i in off until off + len) if (b[i] != 0.toByte()) return false
        return true
    }

    private class Zeros(private var left: Long) : InputStream() {
        override fun read(): Int = if (left > 0) 0.also { left-- } else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L) return -1
            val n = minOf(len.toLong(), left).toInt()
            b.fill(0, off, off + n)
            left -= n
            return n
        }
    }

    @Test
    fun shots() {
        val disk = FakeDisk(app)
        val original = app.jobs
        val settings = app.getSharedPreferences("teste-ajustes", Context.MODE_PRIVATE)
        settings.edit().clear().commit()
        app.jobs = DiscJobs(
            app,
            SafStorage(disk.resolver),
            Leftovers(app.getSharedPreferences("teste", Context.MODE_PRIVATE)),
            settings,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        var scenario = ActivityScenario.launch(MainActivity::class.java)
        fun run(what: () -> Unit) {
            scenario.onActivity { what() }
            rule.waitUntil(60_000) { !app.jobs.state.value.working }
        }
        try {
            disk.file("Nova Racer/media").mkdirs()
            disk.file("Nova Racer/default.xbe").writeBytes(fakeExecutable())
            for (i in 1..240) disk.file("Nova Racer/media/track_$i.dat").writeBytes(ByteArray(4000))
            for (i in 1..3) RandomAccessFile(disk.file("Nova Racer/media/movie_$i.xmv"), "rw").use { it.setLength(MOVIE_BYTES * i) }
            writeFullDisc(disk.file("Nova Racer.iso"))
            run { app.jobs.selectImage(disk.uri("Nova Racer.iso")) }
            assertNotNull("${app.jobs.state.value.message}", app.jobs.state.value.image)

            run { app.jobs.selectFolder(disk.treeOf("Nova Racer")) }
            scenario.onActivity { app.jobs.dismissMessage() }

            for ((tag, subtitle) in listOf("pt-BR" to "Imagens de disco do Xbox", "en" to "Xbox disc images", "es" to "Imágenes de disco de Xbox")) {
                scenario.onActivity { AppLanguage.set(it, tag) }
                Screen.waitForText(subtitle)
                // Uma tela nova para cada idioma, em vez da que foi recriada pela troca.
                scenario.close()
                scenario = ActivityScenario.launch(MainActivity::class.java)
                Screen.waitForText(subtitle)
                rule.onNode(hasScrollToNodeAction()).performScrollToIndex(0)
                shoot("pasta-$tag")
                rule.onNode(hasScrollToNodeAction()).performScrollToIndex(1)
                shoot("imagem-$tag")
            }
        } finally {
            scenario.onActivity { AppLanguage.set(it, "") }
            scenario.close()
            app.jobs = original
            disk.root.deleteRecursively()
        }
    }

    private fun shoot(name: String) {
        rule.waitForIdle()
        // Espera a barra do sistema e a rolagem assentarem.
        Thread.sleep(700)
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        // Metade do tamanho: nítido no README e leve no repositório.
        val small = Bitmap.createScaledBitmap(shot.copy(Bitmap.Config.ARGB_8888, false), shot.width / 2, shot.height / 2, true)
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { small.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        const val MOVIE_BYTES = 620_000_000L
    }
}
