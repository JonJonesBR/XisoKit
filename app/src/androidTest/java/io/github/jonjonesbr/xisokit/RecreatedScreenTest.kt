package io.github.jonjonesbr.xisokit

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import io.github.jonjonesbr.xisokit.storage.Leftovers
import io.github.jonjonesbr.xisokit.storage.SafStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** O que acontece quando o Android recria a tela: ao girar o aparelho e ao trocar o idioma. */
class RecreatedScreenTest {

    private val app: XisoKitApp = ApplicationProvider.getApplicationContext()
    private lateinit var original: DiscJobs
    private lateinit var disk: FakeDisk
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        disk = FakeDisk(app)
        disk.file("jogo/media").mkdirs()
        disk.file("jogo/default.xbe").writeBytes(ByteArray(5000))
        for (i in 0 until 40) disk.file("jogo/media/faixa_$i.wma").writeBytes(ByteArray(3000))
        original = app.jobs
        // A imagem é feita por fora: na tela só entra ela, e os botões aparecem sem precisar rolar.
        val maker = newJobs()
        maker.selectFolder(disk.treeOf("jogo"))
        Screen.waitFor("a pasta lida") { !maker.state.value.working }
        maker.createFromFolder(disk.newOutput("jogo.iso"))
        Screen.waitFor("a imagem pronta") { !maker.state.value.working }
        app.jobs = newJobs()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun newJobs() = DiscJobs(
        app,
        SafStorage(disk.resolver),
        Leftovers(app.getSharedPreferences("teste", Context.MODE_PRIVATE)),
        app.getSharedPreferences("teste-ajustes", Context.MODE_PRIVATE),
        CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    @After
    fun tearDown() {
        scenario.close()
        app.jobs = original
        disk.root.deleteRecursively()
    }

    private fun run(what: () -> Unit) {
        scenario.onActivity { what() }
        Screen.waitFor("o fim da tarefa") { !app.jobs.state.value.working }
    }

    @Test
    fun contentsAndFilterSurviveRotation() {
        run { app.jobs.selectImage(disk.uri("jogo.iso")) }
        Screen.tap(app.getString(R.string.view_contents))
        Screen.type("faixa_7")
        Screen.waitFor("a lista filtrada") { Screen.shows("/media/faixa_7.wma") && !Screen.shows("faixa_12.wma") }

        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        Screen.waitFor("a tela girada") {
            var landscape = false
            scenario.onActivity { landscape = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
            landscape
        }
        Screen.waitFor("a lista ainda filtrada") { Screen.shows("/media/faixa_7.wma") && !Screen.shows("faixa_12.wma") }
    }

    @Test
    fun languageChangesTheScreenAndTheMessages() {
        try {
            Screen.tap(app.getString(R.string.language))
            Screen.tap("Español")
            Screen.waitForText("Elegir carpeta")
            assertEquals("Elige la carpeta primero.", app.getString(R.string.need_folder))
            // As mensagens das tarefas também mudam.
            run { app.jobs.verifyImage() }
            assertTrue(app.jobs.state.value.message!!.text, app.jobs.state.value.message!!.text.contains("Abre"))
        } finally {
            scenario.onActivity { AppLanguage.set(it, "") }
        }
        Screen.waitForText("Choose folder")
        assertEquals("Choose the folder first.", app.getString(R.string.need_folder))
    }
}
