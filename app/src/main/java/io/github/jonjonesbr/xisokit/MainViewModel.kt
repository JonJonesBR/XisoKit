package io.github.jonjonesbr.xisokit

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.StateFlow

/** Liga a tela às tarefas do app. */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val jobs = (app as XisoKitApp).jobs
    val state: StateFlow<UiState> = jobs.state

    fun cancel() = jobs.cancel()
    fun resolveLeftover(delete: Boolean) = jobs.resolveLeftover(delete)
    fun dismissMessage() = jobs.dismissMessage()
    fun selectFolder(uri: Uri) = jobs.selectFolder(uri)
    fun useGameFolder() = jobs.useGameFolder()
    fun setFullCheck(on: Boolean) = jobs.setFullCheck(on)
    fun createFromFolder(output: Uri) = jobs.createFromFolder(output)
    fun selectImage(uri: Uri) = jobs.selectImage(uri)
    fun convertImage(output: Uri) = jobs.convertImage(output)
    fun extractImage(tree: Uri) = jobs.extractImage(tree)
    fun verifyImage() = jobs.verifyImage()
    fun contentsAsText(): String = jobs.contentsAsText()
}
