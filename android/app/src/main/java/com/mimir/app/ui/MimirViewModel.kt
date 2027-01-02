package com.mimir.app.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mimir.app.data.MimirDatabase
import com.mimir.app.engine.CloudAiClient
import com.mimir.app.engine.FileIngestor
import com.mimir.app.engine.IntelligenceEngine
import com.mimir.app.model.AskEntry
import com.mimir.app.model.CollectionInfo
import com.mimir.app.model.DashboardStats
import com.mimir.app.model.KnowledgeItem
import com.mimir.app.model.KnowledgeTask
import com.mimir.app.model.LivePreviewResult
import com.mimir.app.model.MimirSettings
import com.mimir.app.model.RelatedItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class MimirTab { HOME, CAPTURE, LIBRARY, TASKS, ASK }

data class MimirUiState(
    val activeTab: MimirTab = MimirTab.HOME,
    val stats: DashboardStats = DashboardStats(),
    val recentItems: List<KnowledgeItem> = emptyList(),
    val homePendingTasks: List<KnowledgeTask> = emptyList(),
    val collections: List<CollectionInfo> = emptyList(),
    val libraryItems: List<KnowledgeItem> = emptyList(),
    val selectedItem: KnowledgeItem? = null,
    val relatedItems: List<RelatedItem> = emptyList(),
    val detailTab: String = "structured",
    val highlightQuote: String = "",
    val libraryQuery: String = "",
    val libraryKind: String = "all",
    val libraryCollectionId: Long? = null,
    val favoritesOnly: Boolean = false,
    val tasks: List<KnowledgeTask> = emptyList(),
    val taskFilter: String = "all",
    val duplicateGroups: List<List<KnowledgeTask>> = emptyList(),
    val askHistory: List<AskEntry> = emptyList(),
    val askScopeCollectionId: Long? = null,
    val settings: MimirSettings = MimirSettings(),
    val semanticIndexCount: Int = 0,
    val livePreview: LivePreviewResult = LivePreviewResult(),
    val isBusy: Boolean = false,
    val statusBanner: String? = null
)

class MimirViewModel(application: Application) : AndroidViewModel(application) {

    private val db = MimirDatabase(application)
    private val _uiState = MutableStateFlow(MimirUiState())
    val uiState: StateFlow<MimirUiState> = _uiState.asStateFlow()

    init {
        refreshAll()
    }

    fun selectTab(tab: MimirTab) {
        _uiState.update { it.copy(activeTab = tab) }
        refreshAll()
    }

    fun clearBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    fun refreshAll() {
        viewModelScope.launch(Dispatchers.IO) {
            val s = _uiState.value
            val stats = db.dashboardStats()
            val recent = db.listItems(limit = 5)
            val pending = db.listTasks("pending").take(8)
            val cols = db.listCollections()
            val items = db.listItems(
                query = s.libraryQuery,
                inputKind = s.libraryKind,
                collectionId = s.libraryCollectionId,
                favoritesOnly = s.favoritesOnly,
                limit = 120
            )
            val selected = s.selectedItem?.let { cur -> db.getItem(cur.id) } ?: items.firstOrNull()
            val related = selected?.let { db.findRelatedItems(it.id) } ?: emptyList()
            val tasks = db.listTasks(s.taskFilter)
            val dupGroups = db.findDuplicateTaskGroups()
            val askHist = db.listAskHistory()
            val settings = db.getSettings()
            val vecCount = db.embeddingCount()

            _uiState.update {
                it.copy(
                    stats = stats,
                    recentItems = recent,
                    homePendingTasks = pending,
                    collections = cols,
                    libraryItems = items,
                    selectedItem = selected,
                    relatedItems = related,
                    tasks = tasks,
                    duplicateGroups = dupGroups,
                    askHistory = askHist,
                    settings = settings,
                    semanticIndexCount = vecCount
                )
            }
        }
    }

    fun updateLivePreview(transcript: String) {
        viewModelScope.launch(Dispatchers.Default) {
            val preview = if (transcript.isBlank()) LivePreviewResult() else IntelligenceEngine.quickLivePreview(transcript)
            _uiState.update { it.copy(livePreview = preview) }
        }
    }

    fun captureTextOrUrl(
        title: String,
        text: String,
        url: String,
        inputKind: String,
        outputMode: String,
        collectionId: Long?,
        onDone: (String) -> Unit
    ) {
        val cleanUrl = url.trim()
        val cleanText = text.trim()
        if (cleanUrl.isEmpty() && cleanText.isEmpty()) {
            onDone("Enter text, voice transcript, or a URL first.")
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val (kind, titleHint, orig, ext, srcRef) = if (cleanUrl.isNotEmpty()) {
                    val fetched = FileIngestor.fetchUrlContent(cleanUrl)
                    Five(
                        "link",
                        title.ifBlank { fetched.suggestedTitle },
                        fetched.originalInput,
                        fetched.extractedText,
                        fetched.sourceRef
                    )
                } else {
                    val k = if (inputKind in setOf("voice", "text", "conversation")) inputKind else "text"
                    Five(k, title.trim(), cleanText, cleanText, if (k == "voice") "Mobile Mic" else "Direct Input")
                }

                val settings = withContext(Dispatchers.IO) { db.getSettings() }
                val analysis = CloudAiClient.analyzeHybrid(
                    text = ext,
                    titleHint = titleHint,
                    inputKind = kind,
                    outputMode = outputMode,
                    settings = settings
                )
                val saved = withContext(Dispatchers.IO) {
                    db.saveKnowledgeItem(
                        analysis = analysis,
                        inputKind = kind,
                        outputMode = outputMode,
                        sourceRef = srcRef,
                        originalInput = orig,
                        extractedText = analysis.resolvedText ?: ext,
                        collectionId = collectionId
                    )
                }
                _uiState.update {
                    it.copy(
                        selectedItem = saved,
                        detailTab = "structured",
                        highlightQuote = "",
                        activeTab = MimirTab.LIBRARY,
                        isBusy = false
                    )
                }
                refreshAll()
                onDone("Saved \"${saved.title}\" (${saved.tasks.size} tasks)")
            } catch (e: Exception) {
                _uiState.update { it.copy(isBusy = false) }
                onDone("Capture failed: ${e.message ?: "error"}")
            }
        }
    }

    fun captureUris(uris: List<Uri>, outputMode: String, collectionId: Long?, onDone: (String) -> Unit) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val ctx = getApplication<Application>()
            val settings = withContext(Dispatchers.IO) { db.getSettings() }
            var firstSaved: KnowledgeItem? = null
            var failed = 0

            for (uri in uris) {
                try {
                    val ingested = FileIngestor.ingestUri(ctx, uri)
                    val analysis = CloudAiClient.analyzeHybrid(
                        text = ingested.extractedText,
                        titleHint = ingested.suggestedTitle,
                        inputKind = ingested.inputKind,
                        outputMode = outputMode,
                        settings = settings,
                        imageBase64 = ingested.imageBase64,
                        imageMime = ingested.imageMime,
                        audioBase64 = ingested.audioBase64,
                        audioMime = ingested.audioMime,
                        sourceFilename = ingested.sourceRef
                    )
                    val provider = if (ingested.processingEngine != null && ingested.processingEngine !in analysis.providerUsed) {
                        "${analysis.providerUsed} + ${ingested.processingEngine}"
                    } else analysis.providerUsed
                    val saved = withContext(Dispatchers.IO) {
                        db.saveKnowledgeItem(
                            analysis = analysis.copy(providerUsed = provider),
                            inputKind = ingested.inputKind,
                            outputMode = outputMode,
                            sourceRef = ingested.sourceRef,
                            originalInput = ingested.originalInput,
                            extractedText = analysis.resolvedText ?: ingested.extractedText,
                            collectionId = collectionId
                        )
                    }
                    if (firstSaved == null) firstSaved = saved
                } catch (_: Exception) {
                    failed++
                }
            }
            _uiState.update {
                it.copy(
                    isBusy = false,
                    selectedItem = firstSaved ?: it.selectedItem,
                    activeTab = if (firstSaved != null) MimirTab.LIBRARY else it.activeTab
                )
            }
            refreshAll()
            val msg = if (firstSaved != null) "Processed ${uris.size - failed} file(s)" else "Could not import selected file(s)"
            onDone(msg)
        }
    }

    fun captureRecordedAudio(file: File, title: String, outputMode: String, collectionId: Long?, onDone: (String) -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            try {
                val ingested = FileIngestor.ingestRecordedAudioFile(file, title)
                val settings = withContext(Dispatchers.IO) { db.getSettings() }
                val analysis = CloudAiClient.analyzeHybrid(
                    text = ingested.extractedText,
                    titleHint = ingested.suggestedTitle,
                    inputKind = "audio",
                    outputMode = outputMode,
                    settings = settings,
                    audioBase64 = ingested.audioBase64,
                    audioMime = ingested.audioMime,
                    sourceFilename = file.name
                )
                val saved = withContext(Dispatchers.IO) {
                    db.saveKnowledgeItem(
                        analysis = analysis,
                        inputKind = "audio",
                        outputMode = outputMode,
                        sourceRef = file.name,
                        originalInput = ingested.originalInput,
                        extractedText = analysis.resolvedText ?: ingested.extractedText,
                        collectionId = collectionId
                    )
                }
                _uiState.update { it.copy(isBusy = false, selectedItem = saved, activeTab = MimirTab.LIBRARY) }
                refreshAll()
                onDone("Saved \"${saved.title}\"")
            } catch (e: Exception) {
                _uiState.update { it.copy(isBusy = false) }
                onDone("Audio capture error: ${e.message}")
            }
        }
    }

    fun setLibrarySearch(query: String) {
        _uiState.update { it.copy(libraryQuery = query) }
        refreshAll()
    }

    fun setLibraryFilter(kind: String, favoritesOnly: Boolean = false) {
        _uiState.update { it.copy(libraryKind = kind, favoritesOnly = favoritesOnly) }
        refreshAll()
    }

    fun setLibraryCollectionFilter(collectionId: Long?) {
        _uiState.update { it.copy(libraryCollectionId = collectionId) }
        refreshAll()
    }

    fun selectItem(itemId: Long, detailTab: String = "structured", quote: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            val found = db.getItem(itemId)
            val related = found?.let { db.findRelatedItems(it.id) } ?: emptyList()
            _uiState.update {
                it.copy(
                    selectedItem = found,
                    relatedItems = related,
                    detailTab = detailTab,
                    highlightQuote = quote,
                    activeTab = MimirTab.LIBRARY
                )
            }
        }
    }

    fun setDetailTab(tab: String) {
        _uiState.update { it.copy(detailTab = tab) }
    }

    fun saveUserNotes(itemId: Long, notes: String, onDone: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateItem(itemId, userNotes = notes)
            withContext(Dispatchers.Main) { onDone() }
            refreshAll()
        }
    }

    fun assignItemCollection(itemId: Long, collectionId: Long?) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateItem(itemId, collectionId = collectionId, clearCollection = collectionId == null)
            refreshAll()
        }
    }

    fun toggleFavorite(itemId: Long, fav: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateItem(itemId, isFavorite = fav)
            refreshAll()
        }
    }

    fun deleteItem(itemId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteItem(itemId)
            _uiState.update { it.copy(selectedItem = null) }
            refreshAll()
        }
    }

    fun createCollection(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { db.createCollection(name) }
            refreshAll()
        }
    }

    fun setTaskFilter(status: String) {
        _uiState.update { it.copy(taskFilter = status) }
        refreshAll()
    }

    fun addManualTask(title: String, due: String, priority: String) {
        if (title.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            db.createTask(title, priority, due)
            refreshAll()
        }
    }

    fun toggleTaskDone(taskId: Long, done: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateTask(taskId, status = if (done) "done" else "pending")
            refreshAll()
        }
    }

    fun editTask(taskId: Long, title: String, due: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateTask(taskId, title = title, dueLabel = due)
            refreshAll()
        }
    }

    fun deleteTask(taskId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deleteTask(taskId)
            refreshAll()
        }
    }

    fun mergeAllDuplicateTasks(onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val groups = db.findDuplicateTaskGroups()
            for (g in groups) {
                if (g.size >= 2) db.mergeTasks(g[0].id, g.drop(1).map { it.id })
            }
            withContext(Dispatchers.Main) { onDone("Merged ${groups.size} duplicate group(s)") }
            refreshAll()
        }
    }

    fun setAskScope(collectionId: Long?) {
        _uiState.update { it.copy(askScopeCollectionId = collectionId) }
    }

    fun askQuestion(question: String) {
        val q = question.trim()
        if (q.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val scopeCol = _uiState.value.askScopeCollectionId
            val result = withContext(Dispatchers.IO) {
                val items = db.listItems(collectionId = scopeCol, limit = 200)
                val tasks = db.listTasks("all")
                val settings = db.getSettings()
                val res = CloudAiClient.askHybrid(
                    q,
                    items,
                    tasks,
                    settings,
                    if (scopeCol != null) "collection:$scopeCol" else "all"
                )
                db.saveAskExchange(res)
            }
            _uiState.update { it.copy(isBusy = false) }
            refreshAll()
        }
    }

    fun clearAskHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            db.clearAskHistory()
            refreshAll()
        }
    }

    fun saveSettings(settings: MimirSettings) {
        viewModelScope.launch(Dispatchers.IO) {
            db.updateSettings(settings)
            refreshAll()
        }
    }

    fun rebuildIndex(onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val count = db.rebuildEmbeddings()
            withContext(Dispatchers.Main) { onDone("Rebuilt $count semantic vectors") }
            refreshAll()
        }
    }

    fun createExportVaultIntent(): Intent {
        val ctx = getApplication<Application>()
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "mimir-vault-backup.json")
        file.writeText(db.exportVaultJsonString(), Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun createMarkdownExportIntent(item: KnowledgeItem): Intent {
        val ctx = getApplication<Application>()
        val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "mimir-item-${item.id}.md")
        val md = buildString {
            appendLine("# ${item.title}")
            appendLine("*Domain: ${item.detectedDomain} · Source: ${item.sourceRef} · Engine: ${item.providerUsed}*\n")
            appendLine("## Summary\n${item.summary}\n")
            if (item.structured.highlights.isNotEmpty()) {
                appendLine("## Key Points")
                item.structured.highlights.forEach { appendLine("- $it") }
                appendLine()
            }
            if (item.structured.decisions.isNotEmpty()) {
                appendLine("## Decisions")
                item.structured.decisions.forEach { appendLine("- $it") }
                appendLine()
            }
            if (item.tasks.isNotEmpty()) {
                appendLine("## Action Items")
                item.tasks.forEach { appendLine("- [${if (it.status == "done") "x" else " "}] ${it.title} (${it.dueLabel.ifBlank { "No deadline" }})") }
                appendLine()
            }
            if (item.userNotes.isNotBlank()) {
                appendLine("## Personal Notes\n${item.userNotes}\n")
            }
        }
        file.writeText(md, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun importVaultFromUri(uri: Uri, onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val msg = runCatching {
                val raw = ctx.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: error("Cannot read backup file.")
                val report = db.importVaultJsonString(raw)
                "Restored ${report.importedItems} item(s), ${report.importedTasks} task(s)"
            }.getOrElse { "Import failed: ${it.message}" }
            withContext(Dispatchers.Main) { onDone(msg) }
            refreshAll()
        }
    }

    private data class Five<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
}
