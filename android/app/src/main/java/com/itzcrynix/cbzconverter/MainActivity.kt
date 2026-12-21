package com.itzcrynix.cbzconverter

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.itzcrynix.cbzconverter.databinding.ActivityMainBinding
import com.itzcrynix.cbzconverter.databinding.DialogAboutBinding
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private val adapter = ResultsAdapter(::openPdf)

    private val pickFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            viewModel.convertFiles(uris)
        }

    private val pickFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.let(viewModel::convertFolder)
        }

    private val pickOutput =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) {
                viewModel.outputFolderDismissed()
                return@registerForActivityResult
            }
            try {
                contentResolver.takePersistableUriPermission(uri, MainViewModel.TREE_FLAGS)
                viewModel.setOutputFolder(uri)
            } catch (e: SecurityException) {
                viewModel.outputFolderDismissed()
                snackbar(R.string.error_output_folder)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        binding.toolbar.inflateMenu(R.menu.main)
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_about) {
                showAbout()
                true
            } else false
        }

        binding.results.layoutManager = LinearLayoutManager(this)
        binding.results.adapter = adapter

        binding.convertFiles.setOnClickListener { pickFiles.launch(ARCHIVE_MIME_TYPES) }
        binding.convertFolder.setOnClickListener { pickFolder.launch(null) }
        binding.changeOutput.setOnClickListener { pickOutput.launch(viewModel.state.value.outputFolder) }
        binding.cancel.setOnClickListener { viewModel.cancel() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.state.collect(::render) }
                launch {
                    viewModel.events.collect { event ->
                        when (event) {
                            MainViewModel.Event.ChooseOutputFolder -> {
                                Toast.makeText(this@MainActivity, R.string.choose_output_first, Toast.LENGTH_LONG).show()
                                pickOutput.launch(null)
                            }
                            MainViewModel.Event.NoArchivesInFolder -> snackbar(R.string.no_archives_in_folder)
                        }
                    }
                }
            }
        }

        if (savedInstanceState == null) handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncoming(intent)
    }

    /** Files opened with, or shared to, the app from a file manager. */
    private fun handleIncoming(intent: Intent?) {
        intent ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isEmpty()) return
        if (viewModel.state.value.running) {
            snackbar(R.string.busy)
        } else {
            viewModel.convertFiles(uris)
        }
    }

    private fun render(state: MainViewModel.UiState) {
        binding.outputFolder.text = state.outputFolderName ?: getString(R.string.output_folder_none)
        binding.convertFiles.isEnabled = !state.running
        binding.convertFolder.isEnabled = !state.running
        binding.changeOutput.isEnabled = !state.running

        binding.progressCard.visibility = if (state.running) View.VISIBLE else View.GONE
        if (state.running) {
            binding.progressTitle.text = getString(R.string.progress_file, state.fileIndex, state.fileCount)
            binding.progressName.text = state.currentName.orEmpty()
            if (state.pageCount > 0) {
                binding.progressBar.isIndeterminate = false
                binding.progressBar.max = state.pageCount
                binding.progressBar.setProgressCompat(state.pagesDone, true)
                binding.progressPages.text = getString(R.string.progress_pages, state.pagesDone, state.pageCount)
            } else {
                binding.progressBar.isIndeterminate = true
                binding.progressPages.text = getString(R.string.progress_preparing)
            }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        val hasItems = state.items.isNotEmpty()
        binding.resultsHeader.visibility = if (hasItems) View.VISIBLE else View.GONE
        binding.empty.visibility = if (hasItems) View.GONE else View.VISIBLE
        binding.summary.visibility = if (hasItems && !state.running) View.VISIBLE else View.GONE
        if (hasItems && !state.running) {
            binding.summary.text = getString(R.string.summary, state.succeeded, state.items.size)
        }
        adapter.submitList(state.items)
    }

    private fun openPdf(output: CbzConverter.Output) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(output.uri, CbzConverter.PDF_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            snackbar(R.string.no_pdf_viewer)
        }
    }

    private fun showAbout() {
        val about = DialogAboutBinding.inflate(layoutInflater)
        about.aboutVersion.text = getString(R.string.about_version, BuildConfig.VERSION_NAME)
        about.aboutAuthor.text = getString(R.string.about_author, getString(R.string.app_author))
        MaterialAlertDialogBuilder(this)
            .setView(about.root)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun snackbar(text: Int) = Snackbar.make(binding.root, text, Snackbar.LENGTH_LONG).show()

    companion object {
        /** Document providers label .cbz files in many ways; these cover the usual ones. */
        private val ARCHIVE_MIME_TYPES = arrayOf(
            "application/zip",
            "application/x-zip-compressed",
            "application/x-cbz",
            "application/vnd.comicbook+zip",
            "application/octet-stream",
        )
    }
}
