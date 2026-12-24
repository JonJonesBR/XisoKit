package io.github.jonjonesbr.xisokit

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.github.jonjonesbr.xisokit.storage.Leftovers
import io.github.jonjonesbr.xisokit.storage.SafStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch

/** A tarefa longa continua com o app fora da tela, com notificação e botão de cancelar. */
class WorkServiceTest {

    private val app: XisoKitApp = ApplicationProvider.getApplicationContext()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private lateinit var original: DiscJobs
    private lateinit var disk: FakeDisk
    private val gate = CountDownLatch(1)

    @Before
    fun setUp() {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        notifications.cancelAll()
        disk = FakeDisk(app)
        disk.file("jogo").mkdirs()
        disk.file("jogo/default.xbe").writeBytes(ByteArray(5000))
        disk.file("jogo/segura.dat").writeBytes(ByteArray(3_000_000))
        original = app.jobs
        app.jobs = DiscJobs(
            app,
            SafStorage(disk.resolver),
            Leftovers(app.getSharedPreferences("teste", Context.MODE_PRIVATE)),
            app.getSharedPreferences("teste-ajustes", Context.MODE_PRIVATE),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
            onLongTask = { WorkService.start(app) },
        )
    }

    @After
    fun tearDown() {
        gate.countDown()
        waitUntil("a tarefa não terminou") { !app.jobs.state.value.working }
        app.jobs = original
        notifications.cancelAll()
        disk.root.deleteRecursively()
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "$what: ${app.jobs.state.value}" }
            Thread.sleep(20)
        }
    }

    private fun shown(id: Int) = notifications.activeNotifications.firstOrNull { it.id == id }?.notification

    /** Abre o app, começa a gravação e a deixa parada no meio. */
    private fun startHeldTask(): ActivityScenario<MainActivity> {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        app.jobs.selectFolder(disk.treeOf("jogo"))
        waitUntil("a pasta não foi lida") { !app.jobs.state.value.working }
        disk.beforeOpen = { if (it == "segura.dat") gate.await() }
        val output = disk.newOutput("jogo.iso")
        scenario.onActivity { app.jobs.createFromFolder(output) }
        waitUntil("sem notificação de progresso") { shown(WorkService.ID_PROGRESS) != null && app.jobs.state.value.job != null }
        return scenario
    }

    @Test
    fun taskFinishesInTheBackgroundAndTellsTheResult() {
        startHeldTask().use { scenario ->
            scenario.moveToState(Lifecycle.State.CREATED)
            waitUntil("o app continua na tela") { !app.isOnScreen }
            gate.countDown()
            waitUntil("sem notificação de resultado") { shown(WorkService.ID_RESULT) != null }
            waitUntil("o progresso não saiu") { shown(WorkService.ID_PROGRESS) == null }
            assertFalse(app.jobs.state.value.message!!.isError)
            assertEquals(app.jobs.state.value.folder!!.estimatedSize, disk.file("jogo.iso").length())
            // De volta à tela, o resultado já está lá.
            scenario.moveToState(Lifecycle.State.RESUMED)
            waitUntil("a notificação de resultado ficou") { shown(WorkService.ID_RESULT) == null }
        }
    }

    @Test
    fun cancelButtonOfTheNotificationStopsTheTask() {
        startHeldTask().use {
            shown(WorkService.ID_PROGRESS)!!.actions.single().actionIntent.send()
            // O cancelamento chega ao serviço antes de a leitura ser liberada.
            Thread.sleep(1500)
            gate.countDown()
            waitUntil("não cancelou") { !app.jobs.state.value.working }
            assertEquals(app.getString(R.string.op_cancelled), app.jobs.state.value.message!!.text)
            assertFalse(disk.file("jogo.iso").exists())
            waitUntil("o serviço continua ligado") { shown(WorkService.ID_PROGRESS) == null }
        }
    }

    @Test
    fun closingTheScreenDoesNotStopTheTask() {
        startHeldTask().close()
        assertTrue(app.jobs.state.value.working)
        gate.countDown()
        waitUntil("não terminou") { !app.jobs.state.value.working }
        assertFalse(app.jobs.state.value.message!!.isError)
        assertTrue(disk.file("jogo.iso").length() > 3_000_000)
    }
}
