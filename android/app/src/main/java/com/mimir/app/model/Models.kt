package com.mimir.app.model

data class CollectionInfo(
    val id: Long,
    val name: String,
    val color: String = "#8b5cf6",
    val itemCount: Int = 0
)

data class ExtractedEntities(
    val people: List<String> = emptyList(),
    val dates: List<String> = emptyList(),
    val figures: List<String> = emptyList(),
    val links: List<String> = emptyList()
)

data class AdaptiveItem(
    val label: String,
    val detail: String
)

data class StructuredPayload(
    val highlights: List<String> = emptyList(),
    val decisions: List<String> = emptyList(),
    val questions: List<String> = emptyList(),
    val insights: List<String> = emptyList(),
    val entities: ExtractedEntities = ExtractedEntities(),
    val topics: List<String> = emptyList(),
    val adaptiveItems: List<AdaptiveItem> = emptyList()
)

data class TaskDraft(
    val title: String,
    val priority: String = "medium",
    val dueLabel: String = "",
    val sourceQuote: String = ""
)

data class KnowledgeTask(
    val id: Long,
    val itemId: Long?,
    val itemTitle: String = "Manual Task",
    val title: String,
    val priority: String = "medium",
    val dueLabel: String = "",
    val category: String = "General",
    val status: String = "pending",
    val sourceQuote: String = "",
    val updatedAt: Long = 0L
)

data class KnowledgeItem(
    val id: Long,
    val collectionId: Long? = null,
    val contentHash: String = "",
    val title: String,
    val inputKind: String,
    val outputMode: String = "auto",
    val detectedDomain: String = "General",
    val sourceRef: String = "",
    val originalInput: String,
    val extractedText: String,
    val summary: String,
    val userNotes: String = "",
    val structured: StructuredPayload = StructuredPayload(),
    val tags: List<String> = emptyList(),
    val providerUsed: String = "offline-heuristic",
    val isFavorite: Boolean = false,
    val isArchived: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val tasks: List<KnowledgeTask> = emptyList(),
    val matchMode: String? = null,
    val semanticScore: Double = 0.0
)

data class RelatedItem(
    val id: Long,
    val title: String,
    val detectedDomain: String,
    val inputKind: String,
    val summary: String,
    val reason: String,
    val score: Double
)

data class AskCitation(
    val itemId: Long,
    val title: String,
    val domain: String,
    val matchMode: String = "context",
    val excerpt: String = ""
)

data class AskEntry(
    val id: Long = 0L,
    val question: String,
    val answer: String,
    val citations: List<AskCitation> = emptyList(),
    val providerUsed: String = "offline-heuristic",
    val scopeLabel: String = "all"
)

data class DashboardStats(
    val totalItems: Int = 0,
    val voiceSessions: Int = 0,
    val pendingTasks: Int = 0,
    val completedTasks: Int = 0,
    val highPriorityTasks: Int = 0,
    val decisionsTracked: Int = 0
)

data class MimirSettings(
    val aiProvider: String = "offline",
    val modelName: String = "",
    val apiKey: String = "",
    val ollamaUrl: String = "http://localhost:11434",
    val defaultOutputMode: String = "auto"
)

data class LivePreviewResult(
    val wordCount: Int = 0,
    val tasks: List<TaskDraft> = emptyList(),
    val entities: ExtractedEntities = ExtractedEntities(),
    val questions: List<String> = emptyList()
)

data class AnalysisResult(
    val title: String,
    val detectedDomain: String,
    val summary: String,
    val highlights: List<String>,
    val decisions: List<String>,
    val questions: List<String>,
    val insights: List<String>,
    val entities: ExtractedEntities,
    val topics: List<String>,
    val adaptiveItems: List<AdaptiveItem>,
    val tasks: List<TaskDraft>,
    val tags: List<String>,
    val providerUsed: String,
    val resolvedText: String? = null
)

data class VaultImportReport(
    val importedCollections: Int,
    val importedItems: Int,
    val skippedItems: Int,
    val importedTasks: Int
)
