package io.github.jonjonesbr.xisokit

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.jonjonesbr.xisokit.storage.SafStorage
import kotlinx.coroutines.flow.StateFlow

/** Liga a tela às tarefas do app. */
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val jobs = DiscJobs(app, SafStorage(app.contentResolver), viewModelScope)
    val state: StateFlow<UiState> = jobs.state

    override fun onCleared() {
        // A escrita continua em segundo plano mesmo quando a tela é fechada; isto a interrompe.
        jobs.cancel()
    }

    fun cancel() = jobs.cancel()
    fun dismissMessage() = jobs.dismissMessage()
    fun selectFolder(uri: Uri) = jobs.selectFolder(uri)
    fun createFromFolder(output: Uri) = jobs.createFromFolder(output)
    fun selectImage(uri: Uri) = jobs.selectImage(uri)
    fun convertImage(output: Uri) = jobs.convertImage(output)
    fun extractImage(tree: Uri) = jobs.extractImage(tree)
    fun verifyImage() = jobs.verifyImage()
    fun contentsAsText(): String = jobs.contentsAsText()
}
