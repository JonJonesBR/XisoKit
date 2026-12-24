package io.github.jonjonesbr.xisokit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import io.github.jonjonesbr.xisokit.ui.formatBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * Mantém o app vivo enquanto uma tarefa longa roda, com o progresso na notificação. A tarefa em si
 * é do [DiscJobs]; se o Android recusar o serviço, ela roda do mesmo jeito enquanto o app estiver aberto.
 */
class WorkService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watcher: Job? = null
    private var lastStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null

    private val app get() = application as XisoKitApp
    private val notifications get() = getSystemService(NotificationManager::class.java)

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL) {
            if (watcher?.isActive == true) app.jobs.cancel() else stopSelf(startId)
            return START_NOT_STICKY
        }
        createChannels(this)
        if (!goForeground(progressNotification(app.jobs.state.value))) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        holdProcessor()
        watcher?.cancel()
        watcher = scope.launch {
            // Uma atualização por segundo basta (o StateFlow pula as que passaram); o Android descarta notificações em excesso.
            app.jobs.state.takeWhile { it.working }.collect {
                notifications.notify(ID_PROGRESS, progressNotification(it))
                delay(1000)
            }
            if (!app.isOnScreen) app.jobs.state.value.message?.let { notifications.notify(ID_RESULT, resultNotification(it)) }
            // Com o número do último pedido, uma tarefa que acabou de começar não é derrubada.
            stopSelf(lastStartId)
        }
        return START_NOT_STICKY
    }

    private fun goForeground(notification: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ID_PROGRESS, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ID_PROGRESS, notification)
        }
        true
    } catch (e: IllegalStateException) {
        // O Android 12 ou mais novo recusa quando o app já saiu da tela; o 15, quando o tempo do dia acabou.
        Log.w(TAG, "Sem serviço em primeiro plano", e)
        false
    }

    /** Sem isto o processador dorme com a tela apagada, e a gravação para. */
    private fun holdProcessor() {
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XisoKit:tarefa")
            .apply { acquire(MAX_WORK_MS) }
    }

    /** O Android 15 limita este tipo de serviço a seis horas por dia. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun progressNotification(state: UiState): Notification {
        val job = state.job
        val cancel = PendingIntent.getService(
            this, 0, Intent(this, WorkService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_WORK)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(job?.title ?: state.busyText ?: getString(R.string.app_name))
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .addAction(
                Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notification), getString(R.string.cancel), cancel).build(),
            )
        if (job != null) {
            val percent = job.percent
            builder.setProgress(100, percent, false)
            builder.setContentText(getString(R.string.job_progress, percent, formatBytes(job.done), formatBytes(job.total)))
        } else {
            builder.setProgress(0, 0, true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    private fun resultNotification(message: UserMessage): Notification = Notification.Builder(this, CHANNEL_RESULT)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(message.text.lineSequence().first())
        .setStyle(Notification.BigTextStyle().bigText(message.text))
        .setContentIntent(openApp())
        .setAutoCancel(true)
        .build()

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val TAG = "XisoKit"
        private const val ACTION_CANCEL = "io.github.jonjonesbr.xisokit.CANCELAR"
        private const val CHANNEL_WORK = "tarefa"
        private const val CHANNEL_RESULT = "resultado"
        private const val MAX_WORK_MS = 6L * 60 * 60 * 1000
        const val ID_PROGRESS = 1
        const val ID_RESULT = 2

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, WorkService::class.java))
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Sem serviço em primeiro plano", e)
            }
        }

        /** Recriar um canal só atualiza o nome, o que acompanha a troca de idioma. */
        private fun createChannels(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_WORK, context.getString(R.string.channel_work), NotificationManager.IMPORTANCE_LOW),
            )
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_RESULT, context.getString(R.string.channel_result), NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
    }
}
