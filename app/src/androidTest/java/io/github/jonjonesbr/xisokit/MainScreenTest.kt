package io.github.jonjonesbr.xisokit

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import io.github.jonjonesbr.xisokit.storage.Leftovers
import io.github.jonjonesbr.xisokit.storage.SafStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** A tela de verdade, com as tarefas ligadas ao disco de teste. */
class MainScreenTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val app: XisoKitApp = ApplicationProvider.getApplicationContext()
    private lateinit var original: DiscJobs
    private lateinit var disk: FakeDisk
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        disk = FakeDisk(app)
        disk.file("fora/Meu Jogo/media").mkdirs()
        disk.file("fora/Meu Jogo/default.xbe").writeBytes(ByteArray(5000))
        for (i in 0 until 40) disk.file("fora/Meu Jogo/media/faixa_$i.wma").writeBytes(ByteArray(3000))
        original = app.jobs
        val settings = app.getSharedPreferences("teste-ajustes", Context.MODE_PRIVATE)
        settings.edit().clear().commit()
        app.jobs = DiscJobs(
            app,
            SafStorage(disk.resolver),
            Leftovers(app.getSharedPreferences("teste", Context.MODE_PRIVATE)),
            settings,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        scenario.close()
        app.jobs = original
        disk.root.deleteRecursively()
    }

    private fun text(@StringRes id: Int, vararg args: Any): String {
        var result = ""
        scenario.onActivity { result = it.getString(id, *args) }
        return result
    }

    private fun run(what: () -> Unit) {
        scenario.onActivity { what() }
        rule.waitUntil(30_000) { !app.jobs.state.value.working }
    }

    /** Rola a tela até o texto e devolve o elemento. */
    private fun reach(label: String) = rule.run {
        onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(label, substring = true))
        onNodeWithText(label, substring = true)
    }

    private fun currentActivity(): MainActivity? {
        var activity: MainActivity? = null
        scenario.onActivity { activity = it }
        return activity
    }

    private fun openGameImage() {
        run { app.jobs.selectFolder(disk.treeOf("fora/Meu Jogo")) }
        val output = disk.newOutput("jogo.iso")
        run { app.jobs.createFromFolder(output) }
        run { app.jobs.selectImage(output) }
    }

    @Test
    fun opensWithBothActionsReady() {
        reach(text(R.string.choose_folder)).assertIsDisplayed().assertIsEnabled()
        reach(text(R.string.open_image)).assertIsDisplayed().assertIsEnabled()
    }

    @Test
    fun wrongFolderIsFixedWithOneTap() {
        run { app.jobs.selectFolder(disk.treeOf("fora")) }
        reach(text(R.string.use_subfolder, "Meu Jogo")).performClick()
        rule.waitUntil(30_000) { app.jobs.state.value.folder?.name == "Meu Jogo" && !app.jobs.state.value.working }
        reach(text(R.string.create_xiso)).assertIsEnabled()
    }

    @Test
    fun contentsAndFilterSurviveRotation() {
        openGameImage()
        reach(text(R.string.view_contents)).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("faixa_7")
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("faixa_12.wma", substring = true)).fetchSemanticsNodes().isEmpty() }
        val before = System.identityHashCode(currentActivity())
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        Screen.waitFor("a tela girada") {
            System.identityHashCode(currentActivity()) != before &&
                app.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        // O filtro continua escrito, e a lista continua filtrada por ele.
        Screen.waitForText("/media/faixa_7.wma")
        assertFalse(Screen.shows("faixa_12.wma"))
    }

    @Test
    fun fullCheckIsASingleSwitch() {
        reach(text(R.string.options_title))
        rule.onNode(isToggleable()).assertIsOff().performClick()
        rule.waitUntil(5_000) { app.jobs.state.value.fullCheck }
        rule.onNode(isToggleable()).assertIsOn()
    }

    @Test
    fun languageChangesTheScreenAndTheMessages() {
        try {
            rule.onNodeWithText(text(R.string.language), substring = true).performClick()
            rule.onNodeWithText("Español").performClick()
            Screen.waitForText("Elegir carpeta")
            assertEquals("Elige la carpeta primero.", app.getString(R.string.need_folder))
        } finally {
            scenario.onActivity { AppLanguage.set(it, "") }
        }
        Screen.waitForText("Choose folder")
        assertEquals("Choose the folder first.", app.getString(R.string.need_folder))
    }

    @Test
    fun verificationOffersTheReport() {
        openGameImage()
        run { app.jobs.verifyImage() }
        reach(text(R.string.copy_report)).assertIsEnabled()
    }
}
