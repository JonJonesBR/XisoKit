package io.github.jonjonesbr.xisokit

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.jonjonesbr.xisokit.ui.MainScreen
import io.github.jonjonesbr.xisokit.ui.XisoKitTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            XisoKitTheme {
                MainScreen(vm)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as XisoKitApp).isOnScreen = true
        // O resultado já está na tela.
        getSystemService(NotificationManager::class.java).cancel(WorkService.ID_RESULT)
    }

    override fun onStop() {
        (application as XisoKitApp).isOnScreen = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    /** Abre direto uma .iso tocada no gerenciador de arquivos ("Abrir com"). */
    private fun handleIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        vm.selectImage(uri)
    }
}
