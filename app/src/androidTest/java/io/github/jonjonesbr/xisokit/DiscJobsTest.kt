package io.github.jonjonesbr.xisokit

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.jonjonesbr.xisokit.storage.Leftover
import io.github.jonjonesbr.xisokit.storage.Leftovers
import io.github.jonjonesbr.xisokit.storage.SafStorage
import io.github.jonjonesbr.xisokit.ui.shareListIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import kotlin.random.Random

/** As tarefas do app gravando e apagando arquivos de verdade, num provedor de documentos de teste. */
class DiscJobsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val leftovers = Leftovers(context.getSharedPreferences("teste", Context.MODE_PRIVATE))
    private val settings = context.getSharedPreferences("teste-ajustes", Context.MODE_PRIVATE)
    private lateinit var disk: FakeDisk
    private lateinit var jobs: DiscJobs
    private var free: Long? = Long.MAX_VALUE / 2

    @Before
    fun setUp() {
        disk = FakeDisk(context)
        leftovers.clear()
        settings.edit().clear().commit()
        jobs = newJobs()
        val random = Random(7)
        fun put(path: String, size: Int) = disk.file("jogo/$path").apply { parentFile!!.mkdirs() }.writeBytes(random.nextBytes(size))
        put("default.xbe", 5000)
        put("vazio.bin", 0)
        put("media/som.wma", 300_000)
        put("media/fase/mapa.dat", 70_000)
    }

    private fun newJobs() =
        DiscJobs(context, SafStorage(disk.resolver) { free }, leftovers, settings, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "Não aconteceu: ${jobs.state.value}" }
            Thread.sleep(5)
        }
    }

    @After
    fun tearDown() {
        disk.root.deleteRecursively()
    }

    private fun await(what: () -> Unit) {
        what()
        val end = System.currentTimeMillis() + 60_000
        while (jobs.state.value.working) {
            check(System.currentTimeMillis() < end) { "A tarefa não terminou: ${jobs.state.value}" }
            Thread.sleep(5)
        }
    }

    private fun assertMessage(isError: Boolean, vararg parts: String) {
        val message = jobs.state.value.message
        assertNotNull(message)
        for (part in parts) assertTrue("\"$part\" não está em: ${message!!.text}", message!!.text.contains(part))
        assertEquals(message!!.text, isError, message.isError)
    }

    private fun createImage(name: String = "jogo.iso"): File {
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        assertNotNull(jobs.state.value.folder)
        await { jobs.createFromFolder(disk.newOutput(name)) }
        assertMessage(isError = false, name)
        return disk.file(name)
    }

    private fun openImage(uri: Uri) {
        await { jobs.selectImage(uri) }
        assertNotNull("${jobs.state.value.message}", jobs.state.value.image)
    }

    private fun assertSameTree(expected: File, actual: File) {
        fun list(dir: File) = dir.walkTopDown().map { it.relativeTo(dir).path }.sorted().toList()
        assertEquals(list(expected), list(actual))
        expected.walkTopDown().filter { it.isFile }.forEach {
            assertArrayEquals(it.name, it.readBytes(), File(actual, it.relativeTo(expected).path).readBytes())
        }
    }

    @Test
    fun folderBecomesAnImageAndComesBackIdentical() {
        val image = createImage()
        assertEquals(0L, image.length() % 0x10000)
        openImage(disk.uri("jogo.iso"))
        disk.file("saida").mkdirs()
        await { jobs.extractImage(disk.treeOf("saida")) }
        assertMessage(isError = false, "jogo")
        assertSameTree(disk.file("jogo"), disk.file("saida/jogo"))
        await { jobs.verifyImage() }
        assertMessage(isError = false)
    }

    @Test
    fun sourceImageSeenThroughAnotherShortcutIsNotOverwritten() {
        val original = createImage().readBytes()
        openImage(disk.uri("jogo.iso"))
        await { jobs.convertImage(disk.uri("jogo.iso", alias = true)) }
        assertMessage(isError = true, context.getString(R.string.need_other_output))
        assertArrayEquals(original, disk.file("jogo.iso").readBytes())
    }

    @Test
    fun fileOfTheGameFolderIsNotOverwritten() {
        val old = disk.file("jogo/antiga.iso").apply { writeBytes(Random(1).nextBytes(2_000_000)) }
        val before = old.readBytes()
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        // O app também avisa que a imagem antiga entraria na nova.
        assertTrue(jobs.state.value.folder!!.warnings.any { it.args == listOf("antiga.iso") })
        for (alias in listOf(false, true)) {
            await { jobs.createFromFolder(disk.uri("jogo/antiga.iso", alias)) }
            assertMessage(isError = true, "antiga.iso")
            assertArrayEquals(before, old.readBytes())
        }
    }

    @Test
    fun existingFileSurvivesWhenTheDestinationCannotBeOpened() {
        disk.file("importante.iso").writeText("conteúdo antigo")
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        disk.readOnly = true
        await { jobs.createFromFolder(disk.uri("importante.iso")) }
        assertMessage(isError = true, context.getString(R.string.problem_cannot_write))
        assertEquals("conteúdo antigo", disk.file("importante.iso").readText())
    }

    @Test
    fun existingFileSurvivesWhenThereIsNoSpace() {
        disk.file("importante.iso").writeText("conteúdo antigo")
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        free = 1000
        await { jobs.createFromFolder(disk.uri("importante.iso")) }
        assertMessage(isError = true)
        assertEquals("conteúdo antigo", disk.file("importante.iso").readText())
    }

    @Test
    fun emptyFileOfThePickerIsRemovedWhenNothingIsWritten() {
        await { jobs.createFromFolder(disk.newOutput("sobra.iso")) }
        assertMessage(isError = true, context.getString(R.string.need_folder))
        assertFalse(disk.file("sobra.iso").exists())

        await { jobs.selectFolder(disk.treeOf("jogo")) }
        free = 1000
        await { jobs.createFromFolder(disk.newOutput("sobra.iso")) }
        assertMessage(isError = true)
        assertFalse(disk.file("sobra.iso").exists())
    }

    @Test
    fun overwritingALargerFileLeavesNoLeftover() {
        disk.rejectsTruncate = true
        disk.file("grande.iso").writeBytes(Random(2).nextBytes(5_000_000))
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        await { jobs.createFromFolder(disk.uri("grande.iso")) }
        assertMessage(isError = false, "grande.iso")
        assertEquals(jobs.state.value.folder!!.estimatedSize, disk.file("grande.iso").length())
    }

    @Test
    fun cancellingRemovesThePartialImage() {
        disk.file("jogo/filme.xmv").writeBytes(ByteArray(80_000_000))
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        val output = disk.newOutput("parcial.iso")
        await {
            jobs.createFromFolder(output)
            while (jobs.state.value.let { it.working && it.job == null }) Thread.sleep(1)
            jobs.cancel()
        }
        assertMessage(isError = false, context.getString(R.string.op_cancelled))
        assertFalse(disk.file("parcial.iso").exists())
        assertTrue(disk.file("jogo/default.xbe").exists())
    }

    @Test
    fun partialImageThatCannotBeDeletedIsMentioned() {
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        disk.file("jogo/media/som.wma").writeBytes(ByteArray(10))
        disk.refusesDelete = true
        await { jobs.createFromFolder(disk.newOutput("presa.iso")) }
        assertMessage(isError = true, "som.wma", context.getString(R.string.leftover_not_deleted, "presa.iso"))
    }

    @Test
    fun interruptedTaskIsRememberedAndTheFileIsOnlyDeletedOnRequest() {
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        val output = disk.newOutput("metade.iso")
        var marked: Leftover? = null
        disk.beforeOpen = { if (it == "som.wma") marked = leftovers.find() }
        await { jobs.createFromFolder(output) }
        // Durante a gravação o arquivo fica anotado; no fim, a anotação some.
        assertEquals("metade.iso", marked?.name)
        assertNull(leftovers.find())

        // Como se o app tivesse sido encerrado naquela hora.
        leftovers.mark(marked!!)
        jobs = newJobs()
        waitUntil { jobs.state.value.leftover != null }
        jobs.resolveLeftover(delete = false)
        waitUntil { leftovers.find() == null }
        assertTrue(disk.file("metade.iso").exists())

        leftovers.mark(marked!!)
        jobs = newJobs()
        waitUntil { jobs.state.value.leftover != null }
        jobs.resolveLeftover(delete = true)
        waitUntil { leftovers.find() == null }
        assertFalse(disk.file("metade.iso").exists())

        // Se o arquivo já não existe, não há pergunta.
        leftovers.mark(marked!!)
        jobs = newJobs()
        waitUntil { leftovers.find() == null }
        assertNull(jobs.state.value.leftover)
    }

    @Test
    fun sourceThatChangesDuringTheTaskRemovesThePartialImage() {
        await { jobs.selectFolder(disk.treeOf("jogo")) }
        disk.file("jogo/media/som.wma").writeBytes(ByteArray(10))
        await { jobs.createFromFolder(disk.newOutput("ruim.iso")) }
        assertMessage(isError = true, "som.wma")
        assertFalse(disk.file("ruim.iso").exists())
    }

    @Test
    fun extractionNeverTouchesAFolderThatAlreadyHadFiles() {
        createImage()
        openImage(disk.uri("jogo.iso"))
        disk.reusesFolders = true
        val mine = disk.file("saida/jogo/meu save.dat").apply { parentFile!!.mkdirs(); writeText("não apague") }
        await { jobs.extractImage(disk.treeOf("saida")) }
        assertMessage(isError = true, "jogo")
        assertEquals("não apague", mine.readText())
        assertEquals(1, disk.file("saida/jogo").listFiles()!!.size)
    }

    @Test
    fun folderThatCannotBeListedIsUsedButNeverDeleted() {
        createImage("saida.iso")
        openImage(disk.uri("saida.iso"))
        disk.file("destino").mkdirs()
        disk.unlistable = "saida"
        await { jobs.extractImage(disk.treeOf("destino")) }
        assertMessage(isError = false, "saida")
        assertSameTree(disk.file("jogo"), disk.file("destino/saida"))

        // Quando falha, a pasta fica: o app não sabe o que havia nela.
        disk.file("destino/saida").deleteRecursively()
        free = 1000
        await { jobs.extractImage(disk.treeOf("destino")) }
        assertMessage(isError = true)
        assertTrue(disk.file("destino/saida").exists())
    }

    @Test
    fun extractionWithoutSpaceLeavesNothingBehind() {
        createImage()
        openImage(disk.uri("jogo.iso"))
        disk.file("saida").mkdirs()
        free = 1000
        await { jobs.extractImage(disk.treeOf("saida")) }
        assertMessage(isError = true)
        assertEquals(0, disk.file("saida").listFiles()!!.size)
    }

    @Test
    fun namesChangedByAndroidAreReported() {
        disk.file("jogo/a:b.dat").writeText("x")
        createImage()
        openImage(disk.uri("jogo.iso"))
        disk.file("saida").mkdirs()
        await { jobs.extractImage(disk.treeOf("saida")) }
        assertMessage(isError = true, "/a:b.dat", "a_b.dat")
    }

    @Test
    fun fullCheckReadsEverythingBack() {
        jobs.setFullCheck(true)
        // A escolha vale para as próximas vezes.
        jobs = newJobs()
        assertTrue(jobs.state.value.fullCheck)
        createImage()
        assertMessage(isError = false, context.getString(R.string.check_full_ok))

        // Um disco com defeito devolve um byte trocado: nomes e tamanhos continuam certos.
        disk.beforeOpen = { name ->
            val image = disk.file("ruim.iso")
            if (name == "ruim.iso" && image.length() > 0) RandomAccessFile(image, "rw").use {
                it.seek(image.length() - 0x10000 - 1000)
                val byte = it.read()
                it.seek(image.length() - 0x10000 - 1000)
                it.write(byte xor 1)
            }
        }
        await { jobs.createFromFolder(disk.newOutput("ruim.iso")) }
        assertMessage(isError = true, context.getString(R.string.check_full_bad))
    }

    @Test
    fun outerFolderSuggestsTheOneWithTheGame() {
        disk.file("fora/dentro").mkdirs()
        disk.file("jogo").copyRecursively(disk.file("fora/dentro/Meu Jogo"))
        await { jobs.selectFolder(disk.treeOf("fora")) }
        assertEquals("dentro/Meu Jogo", jobs.state.value.folder!!.gameFolder)
        assertNull(jobs.state.value.folder!!.xbe)
        await { jobs.useGameFolder() }
        val folder = jobs.state.value.folder!!
        assertEquals("Meu Jogo", folder.name)
        assertEquals(4, folder.files)
        assertNotNull(folder.xbe)
        assertNull(folder.gameFolder)
        await { jobs.createFromFolder(disk.newOutput("certo.iso")) }
        openImage(disk.uri("certo.iso"))
        assertTrue(jobs.state.value.image!!.entries.any { it.path == "/default.xbe" })
    }

    @Test
    fun verificationReportListsEveryProblem() {
        for (i in 0 until 30) disk.file("jogo/zz/arquivo_$i.dat").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(4000))
        val image = createImage()
        openImage(disk.uri("jogo.iso"))
        RandomAccessFile(image, "rw").use { it.setLength(image.length() - 0x10000 - 80_000) }
        await { jobs.verifyImage() }
        val message = jobs.state.value.message!!
        assertTrue(message.isError)
        val lost = Regex("arquivo_\\d+\\.dat")
        assertEquals(10, lost.findAll(message.text).count())
        assertTrue("${message.report}", lost.findAll(message.report!!).count() > 10)
    }

    @Test
    fun hugeListIsSharedAsAFile() {
        val small = shareListIntent(context, "jogo.iso", "Assunto", "lista curta")
        assertEquals("lista curta", small.getStringExtra(Intent.EXTRA_TEXT))

        val text = "x".repeat(3_000_000)
        val big = shareListIntent(context, "jogo.iso", "Assunto", text)
        assertNull(big.getStringExtra(Intent.EXTRA_TEXT))
        @Suppress("DEPRECATION")
        val uri = big.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals(text, context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
        assertTrue(big.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun cutImageIsReportedBeforeAnyCopy() {
        val image = createImage("cortada.iso")
        // O último arquivo (70 mil bytes) é maior que o preenchimento final, então o corte cai nele.
        RandomAccessFile(image, "rw").use { it.setLength(image.length() - 0x10000 - 1000) }
        openImage(disk.uri("cortada.iso"))
        assertNotNull(jobs.state.value.image!!.incomplete)
        await { jobs.convertImage(disk.newOutput("nova.iso")) }
        assertMessage(isError = true)
        assertFalse(disk.file("nova.iso").exists())
    }
}
