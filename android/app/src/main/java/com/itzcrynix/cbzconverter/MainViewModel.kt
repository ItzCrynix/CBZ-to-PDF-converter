package com.itzcrynix.cbzconverter

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.itzcrynix.cbzconverter.CbzConverter.ConversionException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {

    enum class Status { WAITING, CONVERTING, DONE, FAILED, CANCELLED }

    data class Item(
        val id: Int,
        val sourceName: String,
        val status: Status = Status.WAITING,
        val output: CbzConverter.Output? = null,
        val error: ConversionException.Reason? = null,
    )

    data class UiState(
        val outputFolder: Uri? = null,
        val outputFolderName: String? = null,
        val running: Boolean = false,
        val fileIndex: Int = 0,
        val fileCount: Int = 0,
        val currentName: String? = null,
        val pagesDone: Int = 0,
        val pageCount: Int = 0,
        val items: List<Item> = emptyList(),
    ) {
        val succeeded get() = items.count { it.status == Status.DONE }
        val finished get() = items.count { it.status != Status.WAITING && it.status != Status.CONVERTING }
    }

    sealed interface Event {
        /** No usable output folder: the screen should ask for one. */
        data object ChooseOutputFolder : Event
        data object NoArchivesInFolder : Event
    }

    private val app get() = getApplication<Application>()
    private val prefs = application.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val converter = CbzConverter(application)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _events = Channel<Event>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    private var job: Job? = null
    private var pending: List<Uri> = emptyList()

    init {
        restoreOutputFolder()
    }

    /** Called after the user picked an output folder and the app took a persistable grant. */
    fun setOutputFolder(uri: Uri) {
        val previous = _state.value.outputFolder
        if (previous != null && previous != uri) {
            try {
                app.contentResolver.releasePersistableUriPermission(previous, TREE_FLAGS)
            } catch (e: SecurityException) {
                // Already gone.
            }
        }
        prefs.edit().putString(KEY_OUTPUT, uri.toString()).apply()
        _state.update { it.copy(outputFolder = uri, outputFolderName = folderName(uri)) }
        if (pending.isNotEmpty()) {
            val inputs = pending
            pending = emptyList()
            start(inputs)
        }
    }

    /** The user closed the output folder picker without choosing one. */
    fun outputFolderDismissed() {
        pending = emptyList()
    }

    fun convertFiles(uris: List<Uri>) {
        if (uris.isNotEmpty()) start(uris)
    }

    /** Converts every .cbz / .zip directly inside the folder (not its sub-folders, like the Python version). */
    fun convertFolder(treeUri: Uri) {
        viewModelScope.launch {
            val archives = withContext(Dispatchers.IO) {
                DocumentFile.fromTreeUri(app, treeUri)
                    ?.listFiles()
                    .orEmpty()
                    .filter { it.isFile && it.name?.let(ConversionRules::isArchiveName) == true }
                    .sortedWith(compareBy(ConversionRules.NATURAL_ORDER) { it.name.orEmpty() })
                    .map { it.uri }
            }
            if (archives.isEmpty()) _events.send(Event.NoArchivesInFolder) else start(archives)
        }
    }

    fun cancel() {
        job?.cancel()
    }

    private fun start(inputs: List<Uri>) {
        if (_state.value.running) return
        val output = _state.value.outputFolder?.takeIf(::canWrite)
        if (output == null) {
            pending = inputs
            _state.update { it.copy(outputFolder = null, outputFolderName = null) }
            _events.trySend(Event.ChooseOutputFolder)
            return
        }

        job = viewModelScope.launch {
            val names = withContext(Dispatchers.IO) {
                inputs.map { CbzConverter.displayName(app, it) }
            }
            val items = names.mapIndexed { index, name -> Item(index, name) }
            _state.update {
                it.copy(running = true, fileIndex = 0, fileCount = items.size, items = items)
            }

            try {
                inputs.forEachIndexed { index, uri ->
                    convertOne(index, uri, names[index], output)
                }
            } finally {
                _state.update { state ->
                    state.copy(
                        running = false,
                        currentName = null,
                        items = state.items.map {
                            if (it.status == Status.WAITING || it.status == Status.CONVERTING) {
                                it.copy(status = Status.CANCELLED)
                            } else it
                        },
                    )
                }
            }
        }
    }

    private suspend fun convertOne(index: Int, uri: Uri, name: String, output: Uri) {
        _state.update {
            it.copy(fileIndex = index + 1, currentName = name, pagesDone = 0, pageCount = 0)
                .withItem(index) { item -> item.copy(status = Status.CONVERTING) }
        }
        try {
            val root = DocumentFile.fromTreeUri(app, output)
                ?: throw ConversionException(ConversionException.Reason.CANNOT_WRITE)
            val result = converter.convert(uri, name, root) { done, total ->
                _state.update { it.copy(pagesDone = done, pageCount = total) }
            }
            _state.update { it.withItem(index) { item -> item.copy(status = Status.DONE, output = result) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ConversionException) {
            _state.update { it.withItem(index) { item -> item.copy(status = Status.FAILED, error = e.reason) } }
        } catch (e: Exception) {
            _state.update { it.withItem(index) { item -> item.copy(status = Status.FAILED) } }
        }
    }

    private fun UiState.withItem(index: Int, change: (Item) -> Item) =
        copy(items = items.map { if (it.id == index) change(it) else it })

    private fun restoreOutputFolder() {
        val uri = prefs.getString(KEY_OUTPUT, null)?.let(Uri::parse) ?: return
        if (canWrite(uri)) {
            _state.update { it.copy(outputFolder = uri, outputFolderName = folderName(uri)) }
        } else {
            prefs.edit().remove(KEY_OUTPUT).apply()
        }
    }

    private fun canWrite(uri: Uri): Boolean =
        app.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }

    private fun folderName(uri: Uri): String =
        DocumentFile.fromTreeUri(app, uri)?.name ?: uri.lastPathSegment.orEmpty()

    companion object {
        private const val KEY_OUTPUT = "output_folder"
        const val TREE_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
