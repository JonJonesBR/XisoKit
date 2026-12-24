package io.github.jonjonesbr.xisokit

import android.app.Application
import android.content.Context
import android.content.res.Resources
import io.github.jonjonesbr.xisokit.storage.Leftovers
import io.github.jonjonesbr.xisokit.storage.SafStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Dono das tarefas: elas continuam quando a tela é fechada. */
class XisoKitApp : Application() {

    /** Os testes trocam por tarefas ligadas a um disco de mentira. */
    lateinit var jobs: DiscJobs

    /** Com o app na tela, o resultado já aparece nele e não precisa de notificação. */
    @Volatile
    var isOnScreen = false

    private var localized: Resources? = null

    /** As mensagens das tarefas saem daqui, então precisam do idioma escolhido no app. */
    override fun getResources(): Resources = localized ?: super.getResources()

    fun applyLanguage() {
        localized = AppLanguage.wrap(baseContext).let { if (it === baseContext) null else it.resources }
    }

    override fun onCreate() {
        super.onCreate()
        applyLanguage()
        jobs = DiscJobs(
            context = this,
            storage = SafStorage(contentResolver),
            leftovers = Leftovers(getSharedPreferences("gravacao", Context.MODE_PRIVATE)),
            settings = getSharedPreferences("ajustes", Context.MODE_PRIVATE),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
            onLongTask = { WorkService.start(this) },
        )
    }
}
