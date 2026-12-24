package io.github.jonjonesbr.xisokit

import android.app.Application
import android.content.Context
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

    override fun onCreate() {
        super.onCreate()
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
