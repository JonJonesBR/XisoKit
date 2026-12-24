package io.github.jonjonesbr.xisokit

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jonjonesbr.xisokit.core.ImageLayout
import io.github.jonjonesbr.xisokit.core.Xdvdfs
import io.github.jonjonesbr.xisokit.storage.Leftovers
import io.github.jonjonesbr.xisokit.storage.SafStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import java.io.File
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
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        fun run(what: () -> Unit) {
            scenario.onActivity { what() }
            rule.waitUntil(60_000) { !app.jobs.state.value.working }
        }
        try {
            disk.file("Nova Racer/media").mkdirs()
            disk.file("Nova Racer/default.xbe").writeBytes(fakeExecutable())
            for (i in 1..240) disk.file("Nova Racer/media/track_$i.dat").writeBytes(ByteArray(4000))
            run { app.jobs.selectFolder(disk.treeOf("Nova Racer")) }
            val small = disk.newOutput("small.iso")
            run { app.jobs.createFromFolder(small) }

            // Imagem completa do disco: a partição do jogo no lugar certo e o resto vazio (não ocupa espaço).
            RandomAccessFile(disk.file("Nova Racer.iso"), "rw").use {
                it.seek(ImageLayout.XGD1.partitionOffset)
                it.write(disk.file("small.iso").readBytes())
                it.setLength(7_825_162_240)
            }
            run { app.jobs.selectImage(disk.uri("Nova Racer.iso")) }
            assertNotNull("${app.jobs.state.value.message}", app.jobs.state.value.image)

            for (i in 1..3) RandomAccessFile(disk.file("Nova Racer/media/movie_$i.xmv"), "rw").use { it.setLength(620_000_000L * i) }
            run { app.jobs.selectFolder(disk.treeOf("Nova Racer")) }
            scenario.onActivity { app.jobs.dismissMessage() }

            for ((tag, ready) in listOf("pt-BR" to "Criar XISO", "en" to "Create XISO", "es" to "Crear XISO")) {
                scenario.onActivity { AppLanguage.set(it, tag) }
                rule.waitUntil(20_000) { rule.onAllNodes(hasText(ready)).fetchSemanticsNodes().isNotEmpty() }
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
}
