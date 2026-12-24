package io.github.jonjonesbr.xisokit

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import io.github.jonjonesbr.xisokit.core.ImageLayout
import io.github.jonjonesbr.xisokit.core.ImageSource
import io.github.jonjonesbr.xisokit.core.Problem
import io.github.jonjonesbr.xisokit.core.ProblemKind
import io.github.jonjonesbr.xisokit.core.Takedawn
import io.github.jonjonesbr.xisokit.core.XbeInfo
import io.github.jonjonesbr.xisokit.core.XisoEntry
import io.github.jonjonesbr.xisokit.core.XisoException
import io.github.jonjonesbr.xisokit.core.XisoImage
import io.github.jonjonesbr.xisokit.core.XisoNode
import io.github.jonjonesbr.xisokit.core.XisoPlan
import io.github.jonjonesbr.xisokit.core.XisoWriter
import io.github.jonjonesbr.xisokit.core.crc32
import io.github.jonjonesbr.xisokit.core.problem
import io.github.jonjonesbr.xisokit.storage.FolderScan
import io.github.jonjonesbr.xisokit.storage.Leftover
import io.github.jonjonesbr.xisokit.storage.Leftovers
import io.github.jonjonesbr.xisokit.storage.SafStorage
import io.github.jonjonesbr.xisokit.ui.errorText
import io.github.jonjonesbr.xisokit.ui.formatBytes
import io.github.jonjonesbr.xisokit.ui.formatDuration
import io.github.jonjonesbr.xisokit.ui.layoutText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException

data class XbeReport(val info: XbeInfo?, val sha256: String, val status: Takedawn.Status)

data class FolderInfo(
    val name: String,
    val files: Int,
    val dirs: Int,
    val bytes: Long,
    val estimatedSize: Long?,
    val xbe: XbeReport?,
    val warnings: List<Problem>,
    val errors: List<Problem>,
    val skippedHidden: Int,
    /** Subpasta onde está o jogo, quando a pasta escolhida foi a de fora. */
    val gameFolder: String?,
)

data class ImageInfo(
    val name: String,
    val fileSize: Long,
    val layout: ImageLayout,
    val files: Int,
    val dirs: Int,
    val bytes: Long,
    val optimizedSize: Long?,
    val xbe: XbeReport?,
    val entries: List<XisoEntry>,
    val incomplete: Problem?,
    /** Por que a imagem não pode virar XISO, se não puder. */
    val convertErrors: List<Problem>,
    val isXbox360: Boolean,
) {
    val isFullDisc: Boolean get() = layout != ImageLayout.XISO
}

data class JobState(
    val title: String,
    val done: Long,
    val total: Long,
    val current: String,
    val startedAt: Long,
) {
    val percent: Int get() = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
}

/** O report é a versão completa, para copiar, quando o texto da tela é só um resumo. */
data class UserMessage(val text: String, val isError: Boolean, val report: String? = null)

data class UiState(
    val folder: FolderInfo? = null,
    val image: ImageInfo? = null,
    val busyText: String? = null,
    val job: JobState? = null,
    val message: UserMessage? = null,
    val log: List<String> = emptyList(),
    val leftover: Leftover? = null,
    val fullCheck: Boolean = false,
) {
    val working: Boolean get() = busyText != null || job != null
}

/** Cancelamento pedido pelo usuário, com o texto a mostrar. */
private class UserCancel(val text: String) : CancellationException(text)

/** Erro de uso (por exemplo, nada escolhido), com o texto já traduzido. */
private class UserError(val text: String) : Exception(text)

/** Resultado da conferência automática depois de gravar a imagem. */
private enum class CheckStatus { OK, MISMATCH, FAILED, CANCELLED }
private data class CheckResult(val status: CheckStatus, val text: String)

/** Estado e tarefas do app, separados da tela para poderem ser testados sem ela. */
class DiscJobs(
    private val context: Context,
    private val storage: SafStorage,
    private val leftovers: Leftovers,
    private val settings: SharedPreferences,
    private val scope: CoroutineScope,
    private val onLongTask: () -> Unit = {},
) {
    private val _state = MutableStateFlow(UiState(fullCheck = settings.getBoolean(FULL_CHECK, false)))
    val state: StateFlow<UiState> = _state.asStateFlow()

    @Volatile
    private var cancelRequested = false
    private var folderScan: FolderScan? = null
    private var folderUri: Uri? = null
    private var imageUri: Uri? = null

    /** Destino da tarefa em andamento. */
    @Volatile
    private var targetUri: Uri? = null

    /** Nome do arquivo incompleto que o provedor não deixou apagar. */
    private var undeleted: String? = null
    private var lastProgress = 0L

    private val res: Resources get() = context.resources
    private fun str(@StringRes id: Int, vararg args: Any): String = res.getString(id, *args)
    private fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): String =
        res.getQuantityString(id, count, *args)

    init {
        val leftover = leftovers.find()
        storage.releaseAccessExcept(listOfNotNull(leftover?.access))
        if (leftover != null) scope.launch(Dispatchers.IO) {
            // Pode ter sido apagado por fora; aí não há o que perguntar.
            if (storage.displayName(leftover.uri) != null) _state.update { it.copy(leftover = leftover) }
            else leftovers.clear()
        }
    }

    /** Resposta à pergunta sobre o arquivo que ficou incompleto. */
    fun resolveLeftover(delete: Boolean) {
        val leftover = _state.value.leftover ?: return
        _state.update { it.copy(leftover = null) }
        scope.launch(Dispatchers.IO) {
            if (delete) {
                val deleted = storage.delete(leftover.uri)
                message(str(if (deleted) R.string.leftover_deleted else R.string.leftover_not_deleted, leftover.name), isError = !deleted)
            }
            // Se outra tarefa já começou, a anotação que está lá é a dela.
            if (leftovers.find() == leftover) leftovers.clear()
            releaseUnusedAccess()
        }
    }

    private fun releaseUnusedAccess() =
        storage.releaseAccessExcept(listOfNotNull(folderUri, imageUri, targetUri, _state.value.leftover?.access))

    private fun useTarget(uri: Uri) {
        targetUri = uri
        storage.keepAccess(uri, write = true)
    }

    /** Reler a imagem inteira depois de gravar. A escolha vale para as próximas vezes. */
    fun setFullCheck(on: Boolean) {
        settings.edit().putBoolean(FULL_CHECK, on).apply()
        _state.update { it.copy(fullCheck = on) }
    }

    fun cancel() {
        cancelRequested = true
    }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    // ---------------------------------------------------------------- pasta

    fun selectFolder(uri: Uri) = runTask(str(R.string.busy_reading_folder)) {
        val scan = storage.scanFolder(uri) { cancelRequested }
        val (files, _, bytes) = scan.root.totals()
        showFolder(scan)
        folderUri = uri
        storage.keepAccess(uri, write = false)
        releaseUnusedAccess()
        log(plural(R.plurals.log_folder, files, scan.name, files, formatBytes(bytes)))
    }

    /** Troca a pasta escolhida pela subpasta onde o jogo está. */
    fun useGameFolder() = runTask(str(R.string.busy_checking_xbe)) {
        val scan = folderScan ?: throw UserError(str(R.string.need_folder))
        val (path, node) = scan.root.findGameFolder() ?: return@runTask
        showFolder(FolderScan(path.substringAfterLast('/'), node, scan.skippedHidden, scan.sources))
    }

    private fun showFolder(scan: FolderScan) {
        var estimated: Long? = null
        var warnings = emptyList<Problem>()
        var errors = emptyList<Problem>()
        try {
            val plan = XisoWriter.plan(scan.root) { cancelRequested }
            estimated = plan.imageSize
            warnings = plan.warnings + scan.sources
                .filter { it.name.endsWith(".iso", ignoreCase = true) && it.size > 1024 * 1024 }
                .map { problem(ProblemKind.IMAGE_INSIDE_FOLDER, it.name) }
        } catch (e: XisoException) {
            errors = e.problems
        }
        setBusy(str(R.string.busy_checking_xbe))
        val xbe = scan.root.findFile(XisoNode.GAME_EXECUTABLE)?.open?.let { readXbe(it) }
        val (files, dirs, bytes) = scan.root.totals()
        folderScan = scan
        _state.update {
            it.copy(
                folder = FolderInfo(
                    scan.name, files, dirs, bytes, estimated, xbe, warnings, errors, scan.skippedHidden,
                    scan.root.findGameFolder()?.first,
                ),
            )
        }
    }

    /** O jogo continua utilizável sem o cabeçalho; só não dá para mostrá-lo. */
    private fun readXbe(open: () -> InputStream): XbeReport? = try {
        val (info, sha) = XbeInfo.analyze(open()) { cancelRequested }
        XbeReport(info, sha, Takedawn.evaluate(info, sha))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log(str(R.string.log_error, res.errorText(e).lineSequence().first()))
        null
    }

    fun createFromFolder(output: Uri) = runTask(str(R.string.busy_preparing), isLong = true) {
        cleaningUp(output) { started ->
            val scan = folderScan ?: throw UserError(str(R.string.need_folder))
            storage.findOverwritten(scan.sources, output)?.let { throw UserError(str(R.string.need_output_outside, it.name)) }
            val plan = XisoWriter.plan(scan.root) { cancelRequested }
            val name = storage.displayName(output) ?: "image.iso"
            val crc = writeImage(plan, output, name, str(R.string.job_creating, name), started)
            report(R.string.msg_xiso_created, name, plan, verifyWritten(output, name, plan, crc))
        }
    }

    // ---------------------------------------------------------------- imagem

    fun selectImage(uri: Uri) = runTask(str(R.string.busy_reading_image)) {
        storage.openImage(uri).use { src ->
            val img = XisoImage.open(src)
            val root = img.readTree { cancelRequested }
            val all = XisoImage.flatten(root)
            val files = all.filter { !it.isDirectory }
            val xbeEntry = XisoImage.findInRoot(root, XisoNode.GAME_EXECUTABLE)
            setBusy(str(R.string.busy_checking_xbe))
            val xbe = xbeEntry?.let { entry -> readXbe { img.openFile(entry) } }
            var optimized: Long? = null
            var errors = emptyList<Problem>()
            try {
                val node = img.toNode(root, isCancelled = { cancelRequested })
                optimized = XisoWriter.plan(node, isCancelled = { cancelRequested }).imageSize
            } catch (e: XisoException) {
                errors = e.problems
            }
            val incomplete = try {
                img.requireComplete(all)
                null
            } catch (e: XisoException) {
                e.problems.first()
            }
            val name = storage.displayName(uri) ?: "image.iso"
            imageUri = uri
            storage.keepAccess(uri, write = false)
            releaseUnusedAccess()
            _state.update {
                it.copy(
                    image = ImageInfo(
                        name, src.length, img.layout, files.size, all.size - files.size,
                        files.sumOf { f -> f.size }, optimized, xbe, all, incomplete, errors, XisoImage.isXbox360(root),
                    ),
                )
            }
            log(plural(R.plurals.log_image, files.size, name, res.layoutText(img.layout), files.size))
        }
    }

    fun convertImage(output: Uri) = runTask(str(R.string.busy_preparing), isLong = true) {
        cleaningUp(output) { started ->
            val uri = imageUri ?: throw UserError(str(R.string.need_image))
            if (storage.isSameFile(uri, output)) throw UserError(str(R.string.need_other_output))
            storage.openImage(uri).use { src ->
                val img = XisoImage.open(src)
                val root = img.readTree { cancelRequested }
                img.requireComplete(XisoImage.flatten(root))
                val plan = XisoWriter.plan(img.toNode(root, isCancelled = { cancelRequested }), isCancelled = { cancelRequested })
                val name = storage.displayName(output) ?: "image.iso"
                val crc = writeImage(plan, output, name, str(R.string.job_generating, name), started)
                report(R.string.msg_xiso_optimized, name, plan, verifyWritten(output, name, plan, crc))
            }
        }
    }

    fun extractImage(tree: Uri) = runTask(str(R.string.busy_preparing), isLong = true) {
        useTarget(tree)
        val uri = imageUri ?: throw UserError(str(R.string.need_image))
        storage.openImage(uri).use { src ->
            val img = XisoImage.open(src)
            val root = img.readTree { cancelRequested }
            val all = XisoImage.flatten(root)
            img.requireComplete(all)
            val fileCount = all.count { !it.isDirectory }
            val total = all.filter { !it.isDirectory }.sumOf { it.size }
            val baseName = (storage.displayName(uri) ?: "game").substringBeforeLast('.').ifEmpty { "game" }
            startJob(str(R.string.job_extracting, baseName), total)
            val target = storage.createDirectory(storage.treeRoot(tree), baseName)
            val targetName = storage.displayName(target) ?: baseName
            // Há provedores que devolvem uma pasta que já existia. Ela não é nossa: nem mistura, nem apaga.
            val existing = storage.countItems(target)
            if (existing != null && existing > 0) throw XisoException(ProblemKind.FOLDER_NOT_EMPTY, targetName)
            // Sem saber o que há nela, o app extrai, mas não apaga nada se a tarefa parar no meio.
            val isOurs = existing == 0
            if (isOurs) leftovers.mark(Leftover(target, tree, targetName, isFolder = true))
            val renamed = ArrayList<String>()
            var spaceChecked = false
            val buf = ByteArray(1 shl 20)
            var done = 0L
            val cancelText = str(R.string.extract_cancelled, targetName)

            fun extractDir(dir: XisoEntry, parent: Uri) {
                for (entry in dir.children) {
                    if (cancelRequested) throw UserCancel(cancelText)
                    // Nomes vindos de uma imagem podem ser hostis; não deixa virar caminho no destino.
                    if (entry.name.isEmpty() || entry.name == "." || entry.name == ".." ||
                        entry.name.any { it == '/' || it == '\\' || it.code < 0x20 }
                    ) {
                        throw XisoException(ProblemKind.INVALID_CHARACTERS, entry.path)
                    }
                    val created = if (entry.isDirectory) storage.createDirectory(parent, entry.name)
                    else storage.createFile(parent, entry.name)
                    val newName = storage.createdName(created, entry.name)
                    if (newName != entry.name) renamed.add("${entry.path} → $newName")
                    if (entry.isDirectory) {
                        extractDir(entry, created)
                        continue
                    }
                    if (!spaceChecked) storage.requireSpace(created, total)
                    spaceChecked = true
                    img.openFile(entry).use { input ->
                        storage.openOutput(created).use { out ->
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                progress(done, total, entry.path)
                                if (cancelRequested) throw UserCancel(cancelText)
                            }
                        }
                    }
                }
            }

            try {
                extractDir(root, target)
            } catch (e: Throwable) {
                // Cancelou ou falhou no meio: não deixa uma pasta pela metade no destino.
                val removed = isOurs && storage.delete(target)
                if (e is UserCancel) {
                    throw UserCancel(str(if (removed) R.string.extract_cancelled else R.string.extract_cancelled_kept, targetName))
                }
                throw e
            }
            val summary = plural(R.plurals.msg_extracted, fileCount, targetName, fileCount, formatBytes(total))
            if (renamed.isEmpty()) {
                message(summary, isError = false)
            } else {
                val examples = renamed.take(5).joinToString(", ")
                message(summary + "\n" + plural(R.plurals.msg_renamed, renamed.size, renamed.size, examples), isError = true)
            }
        }
    }

    fun verifyImage() = runTask(str(R.string.busy_preparing), isLong = true) {
        val uri = imageUri ?: throw UserError(str(R.string.need_image))
        storage.openImage(uri).use { src ->
            val img = XisoImage.open(src)
            val files = XisoImage.flatten(img.readTree { cancelRequested }).filter { !it.isDirectory }
            val total = files.sumOf { it.size }
            startJob(str(R.string.job_verifying), total)
            val problems = ArrayList<String>()
            val buf = ByteArray(1 shl 20)
            val cancelText = str(R.string.verify_cancelled)
            var done = 0L
            for (entry in files) {
                if (cancelRequested) throw UserCancel(cancelText)
                if (!img.isInsideImage(entry)) {
                    problems.add(str(R.string.verify_beyond_end, entry.path))
                    done += entry.size
                    progress(done, total, entry.path)
                    continue
                }
                try {
                    img.openFile(entry).use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            done += n
                            progress(done, total, entry.path)
                            if (cancelRequested) throw UserCancel(cancelText)
                        }
                    }
                } catch (e: IOException) {
                    problems.add(str(R.string.verify_read_error, entry.path, res.errorText(e)))
                }
            }
            val header = (storage.displayName(uri) ?: "image.iso") + " · " + formatBytes(src.length) + " · " + res.layoutText(img.layout)
            if (problems.isEmpty()) {
                val text = plural(R.plurals.verify_ok, files.size, files.size, formatBytes(total))
                message(text, isError = false, report = header + "\n" + text)
            } else {
                val title = plural(R.plurals.verify_problems, problems.size, problems.size)
                message(title + "\n" + summary(problems, 10), isError = true, report = header + "\n" + title + "\n" + summary(problems, 5000))
            }
        }
    }

    private fun summary(lines: List<String>, limit: Int): String =
        lines.take(limit).joinToString("\n") + if (lines.size > limit) "\n" + str(R.string.and_more, lines.size - limit) else ""

    /** Lista completa do conteúdo como texto, para compartilhar. Chame fora da thread da tela. */
    fun contentsAsText(): String {
        val image = _state.value.image ?: return ""
        val sb = StringBuilder()
        sb.append(image.name).append(" — ").append(res.layoutText(image.layout)).append('\n')
        sb.append(
            str(
                R.string.contents_summary,
                plural(R.plurals.files_count, image.files, image.files),
                plural(R.plurals.folders_count, image.dirs, image.dirs),
                formatBytes(image.bytes),
            ),
        ).append("\n\n")
        for (e in image.entries) {
            if (e.isDirectory) sb.append(e.path).append("/\n")
            else sb.append(e.path).append("  (").append(e.size).append(" bytes)\n")
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- apoio

    private fun runTask(busy: String, isLong: Boolean = false, block: suspend () -> Unit) {
        if (_state.value.working) {
            message(str(R.string.already_working), isError = true)
            return
        }
        cancelRequested = false
        _state.update { it.copy(busyText = busy, message = null) }
        if (isLong) onLongTask()
        scope.launch(Dispatchers.IO) {
            try {
                block()
            } catch (e: UserCancel) {
                log(e.text)
                message(e.text, isError = false)
            } catch (e: UserError) {
                message(e.text, isError = true)
            } catch (e: CancellationException) {
                val text = withUndeleted(str(R.string.op_cancelled))
                log(text)
                message(text, isError = false)
            } catch (e: Throwable) {
                val text = withUndeleted(res.errorText(e))
                log(str(R.string.log_error, text.lineSequence().first()))
                message(text, isError = true)
            } finally {
                if (isLong) {
                    targetUri = null
                    leftovers.clear()
                    releaseUnusedAccess()
                }
                _state.update { it.copy(busyText = null, job = null) }
            }
        }
    }

    private fun withUndeleted(text: String): String {
        val name = undeleted ?: return text
        undeleted = null
        return text + "\n" + str(R.string.leftover_not_deleted, name)
    }

    private fun setBusy(text: String) = _state.update { it.copy(busyText = text) }

    private fun startJob(title: String, total: Long) {
        lastProgress = 0L
        _state.update { it.copy(job = JobState(title, 0, total, "", SystemClock.elapsedRealtime())) }
    }

    private fun progress(done: Long, total: Long, path: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastProgress < 150 && done < total) return
        lastProgress = now
        _state.update { it.copy(job = it.job?.copy(done = done, total = total, current = path)) }
    }

    /**
     * Se a tarefa não terminar, apaga o destino, mas só o que é do app: o arquivo que ele começou a
     * gravar ou o arquivo vazio que o seletor acabou de criar. Um arquivo que já existia e não foi
     * tocado continua lá.
     */
    private fun cleaningUp(output: Uri, block: (started: () -> Unit) -> Unit) {
        var started = false
        useTarget(output)
        try {
            block { started = true }
        } catch (e: Throwable) {
            if ((started || storage.isEmptyFile(output)) && !storage.delete(output)) undeleted = storage.displayName(output)
            throw e
        }
    }

    private fun writeImage(plan: XisoPlan, output: Uri, name: String, title: String, started: () -> Unit): Long {
        startJob(title, plan.dataBytes)
        val startedAt = SystemClock.elapsedRealtime()
        storage.requireSpace(output, plan.imageSize)
        leftovers.mark(Leftover(output, output, name, isFolder = false))
        val crc = storage.openOutput(output).use { out ->
            started()
            val written = XisoWriter.write(plan, out) { done, total, path ->
                progress(done, total, path)
                !cancelRequested
            }
            showChecking()
            out.sync()
            written
        }
        log(str(R.string.log_done, title, formatDuration(SystemClock.elapsedRealtime() - startedAt)))
        return crc
    }

    private fun showChecking() = _state.update { it.copy(job = null, busyText = str(R.string.busy_checking_output)) }

    private fun report(@StringRes text: Int, name: String, plan: XisoPlan, check: CheckResult) = message(
        str(text, name, formatBytes(plan.imageSize), check.text),
        isError = check.status == CheckStatus.MISMATCH || check.status == CheckStatus.FAILED,
    )

    private fun verifyWritten(uri: Uri, name: String, plan: XisoPlan, crc: Long): CheckResult =
        try {
            storage.openImage(uri).use { src ->
                val img = XisoImage.open(src)
                // Confere nome, tamanho e se cada arquivo cabe na imagem, não só a quantidade.
                val bad = plan.mismatches(img) { cancelRequested }
                if (src.length != plan.imageSize) {
                    CheckResult(CheckStatus.MISMATCH, str(R.string.check_wrong_size, formatBytes(src.length), formatBytes(plan.imageSize)))
                } else if (bad.isEmpty()) {
                    val ok = plural(R.plurals.check_ok, plan.fileCount, plan.fileCount)
                    when {
                        !_state.value.fullCheck -> CheckResult(CheckStatus.OK, ok)
                        sameChecksum(src, name, crc) -> CheckResult(CheckStatus.OK, ok + " " + str(R.string.check_full_ok))
                        else -> CheckResult(CheckStatus.MISMATCH, str(R.string.check_full_bad))
                    }
                } else {
                    CheckResult(CheckStatus.MISMATCH, plural(R.plurals.check_mismatch, plan.fileCount, bad.size, plan.fileCount))
                }
            }
        } catch (e: CancellationException) {
            // A imagem já está pronta: cancelar aqui só dispensa a conferência.
            CheckResult(CheckStatus.CANCELLED, str(R.string.check_cancelled))
        } catch (e: Exception) {
            CheckResult(CheckStatus.FAILED, str(R.string.check_failed, res.errorText(e)))
        }

    private fun sameChecksum(image: ImageSource, name: String, expected: Long): Boolean {
        val total = image.length
        startJob(str(R.string.job_full_check, name), total)
        return image.crc32({ cancelRequested }) { done -> progress(done, total, "") } == expected
    }

    private fun message(text: String, isError: Boolean, report: String? = null) =
        _state.update { it.copy(message = UserMessage(text, isError, report)) }

    private fun log(text: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        _state.update { it.copy(log = (listOf("$time  $text") + it.log).take(40)) }
    }

    private companion object {
        const val FULL_CHECK = "conferencia_completa"
    }
}
