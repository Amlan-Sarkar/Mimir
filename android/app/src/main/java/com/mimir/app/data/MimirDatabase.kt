package com.mimir.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.mimir.app.engine.SemanticEngine
import com.mimir.app.model.AnalysisResult
import com.mimir.app.model.AskCitation
import com.mimir.app.model.AskEntry
import com.mimir.app.model.CollectionInfo
import com.mimir.app.model.DashboardStats
import com.mimir.app.model.KnowledgeItem
import com.mimir.app.model.KnowledgeTask
import com.mimir.app.model.MimirSettings
import com.mimir.app.model.RelatedItem
import com.mimir.app.model.StructuredPayload
import com.mimir.app.model.TaskDraft
import com.mimir.app.model.VaultImportReport
import com.mimir.app.model.VaultJson
import org.json.JSONObject
import java.security.MessageDigest

class MimirDatabase(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    @Volatile
    var ftsEnabled: Boolean = true
        private set

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS collections (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL UNIQUE,
                color TEXT NOT NULL DEFAULT '#8b5cf6',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS knowledge_items (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                collection_id INTEGER REFERENCES collections(id) ON DELETE SET NULL,
                content_hash TEXT NOT NULL DEFAULT '',
                title TEXT NOT NULL,
                input_kind TEXT NOT NULL,
                output_mode TEXT NOT NULL DEFAULT 'auto',
                detected_domain TEXT NOT NULL DEFAULT 'General',
                source_ref TEXT NOT NULL DEFAULT '',
                original_input TEXT NOT NULL,
                extracted_text TEXT NOT NULL,
                summary TEXT NOT NULL DEFAULT '',
                user_notes TEXT NOT NULL DEFAULT '',
                structured_json TEXT NOT NULL DEFAULT '{}',
                tags_json TEXT NOT NULL DEFAULT '[]',
                provider_used TEXT NOT NULL DEFAULT 'offline-heuristic',
                is_favorite INTEGER NOT NULL DEFAULT 0,
                is_archived INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_updated ON knowledge_items(updated_at DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_kind ON knowledge_items(input_kind)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_items_collection ON knowledge_items(collection_id)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS item_embeddings (
                item_id INTEGER PRIMARY KEY REFERENCES knowledge_items(id) ON DELETE CASCADE,
                model TEXT NOT NULL,
                dims INTEGER NOT NULL,
                vector_blob BLOB NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tasks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                item_id INTEGER REFERENCES knowledge_items(id) ON DELETE CASCADE,
                title TEXT NOT NULL,
                priority TEXT NOT NULL DEFAULT 'medium',
                due_label TEXT NOT NULL DEFAULT '',
                category TEXT NOT NULL DEFAULT 'General',
                status TEXT NOT NULL DEFAULT 'pending',
                source_quote TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_status ON tasks(status, priority)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_tasks_item ON tasks(item_id)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ask_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                question TEXT NOT NULL,
                answer TEXT NOT NULL,
                citations_json TEXT NOT NULL DEFAULT '[]',
                provider_used TEXT NOT NULL DEFAULT '',
                scope_label TEXT NOT NULL DEFAULT 'all',
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )
            """.trimIndent()
        )

        val ftsColumns = "(item_id, title, detected_domain, summary, user_notes, tags_text, extracted_text)"
        ftsEnabled = try {
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_fts USING fts5 $ftsColumns")
            true
        } catch (_: Exception) {
            try {
                db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS knowledge_fts USING fts4 $ftsColumns")
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun getSettings(): MimirSettings {
        val map = mutableMapOf<String, String>()
        readableDatabase.rawQuery("SELECT key, value FROM settings", null).use { c ->
            while (c.moveToNext()) map[c.getString(0)] = c.getString(1)
        }
        return MimirSettings(
            aiProvider = map["ai_provider"] ?: "offline",
            modelName = map["model_name"] ?: "",
            apiKey = map["api_key"] ?: "",
            ollamaUrl = map["ollama_url"] ?: "http://localhost:11434",
            defaultOutputMode = map["default_output_mode"] ?: "auto"
        )
    }

    fun updateSettings(settings: MimirSettings): MimirSettings {
        val pairs = mapOf(
            "ai_provider" to settings.aiProvider,
            "model_name" to settings.modelName,
            "api_key" to settings.apiKey,
            "ollama_url" to settings.ollamaUrl,
            "default_output_mode" to settings.defaultOutputMode
        )
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((k, v) in pairs) {
                val cv = ContentValues().apply {
                    put("key", k)
                    put("value", v)
                }
                db.insertWithOnConflict("settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return getSettings()
    }

    fun saveKnowledgeItem(
        analysis: AnalysisResult,
        inputKind: String,
        outputMode: String,
        sourceRef: String,
        originalInput: String,
        extractedText: String,
        collectionId: Long? = null,
        userNotes: String = ""
    ): KnowledgeItem {
        val now = System.currentTimeMillis()
        val structured = StructuredPayload(
            highlights = analysis.highlights,
            decisions = analysis.decisions,
            questions = analysis.questions,
            insights = analysis.insights,
            entities = analysis.entities,
            topics = analysis.topics,
            adaptiveItems = analysis.adaptiveItems
        )
        val structuredJson = VaultJson.encodeStructured(structured)
        val tagsJson = VaultJson.encodeTags(analysis.tags)
        val tagsText = analysis.tags.joinToString(" ")
        val contentHash = computeHash(analysis.title, originalInput, extractedText)

        val db = writableDatabase
        var newId = -1L
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                if (collectionId != null) put("collection_id", collectionId) else putNull("collection_id")
                put("content_hash", contentHash)
                put("title", analysis.title)
                put("input_kind", inputKind)
                put("output_mode", outputMode)
                put("detected_domain", analysis.detectedDomain)
                put("source_ref", sourceRef)
                put("original_input", originalInput)
                put("extracted_text", extractedText)
                put("summary", analysis.summary)
                put("user_notes", userNotes)
                put("structured_json", structuredJson)
                put("tags_json", tagsJson)
                put("provider_used", analysis.providerUsed)
                put("is_favorite", 0)
                put("is_archived", 0)
                put("created_at", now)
                put("updated_at", now)
            }
            newId = db.insertOrThrow("knowledge_items", null, cv)
            upsertFtsRow(db, newId, analysis.title, analysis.detectedDomain, analysis.summary, userNotes, tagsText, extractedText)
            upsertEmbeddingRow(db, newId, buildEmbSource(analysis.title, analysis.detectedDomain, analysis.summary, userNotes, tagsText, extractedText), now)

            for (t in analysis.tasks) {
                if (t.title.isBlank()) continue
                val tcv = ContentValues().apply {
                    put("item_id", newId)
                    put("title", t.title)
                    put("priority", t.priority)
                    put("due_label", t.dueLabel)
                    put("category", analysis.detectedDomain)
                    put("status", "pending")
                    put("source_quote", t.sourceQuote)
                    put("created_at", now)
                    put("updated_at", now)
                }
                db.insert("tasks", null, tcv)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return getItem(newId)!!
    }

    fun getItem(itemId: Long): KnowledgeItem? {
        readableDatabase.rawQuery("SELECT * FROM knowledge_items WHERE id = ?", arrayOf(itemId.toString())).use { c ->
            if (!c.moveToFirst()) return null
            val tasks = fetchTasksForItem(readableDatabase, itemId)
            return cursorToItem(c, tasks)
        }
    }

    fun listItems(
        query: String = "",
        inputKind: String = "all",
        collectionId: Long? = null,
        favoritesOnly: Boolean = false,
        includeArchived: Boolean = false,
        limit: Int = 100
    ): List<KnowledgeItem> {
        val db = readableDatabase
        val clauses = mutableListOf<String>()
        val params = mutableListOf<String>()

        if (!includeArchived) clauses.add("k.is_archived = 0")
        if (favoritesOnly) clauses.add("k.is_favorite = 1")
        if (collectionId != null) {
            clauses.add("k.collection_id = ?")
            params.add(collectionId.toString())
        }
        if (inputKind != "all" && inputKind.isNotBlank()) {
            clauses.add("k.input_kind = ?")
            params.add(inputKind)
        }
        val whereSql = if (clauses.isEmpty()) "" else "WHERE ${clauses.joinToString(" AND ")}"
        val cleanQ = query.trim()

        if (cleanQ.isEmpty()) {
            val out = mutableListOf<KnowledgeItem>()
            db.rawQuery(
                "SELECT k.* FROM knowledge_items k $whereSql ORDER BY k.is_favorite DESC, k.updated_at DESC LIMIT ?",
                (params + limit.toString()).toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(c.getColumnIndexOrThrow("id"))
                    out.add(cursorToItem(c, fetchTasksForItem(db, id)))
                }
            }
            return out
        }

        // Hybrid Retrieval: Lexical (FTS + LIKE fallback) + Dense 256-dim Cosine + RRF
        val lexIds = mutableListOf<Long>()
        val like = "%$cleanQ%"
        val lexExtra = "(k.title LIKE ? OR k.summary LIKE ? OR k.extracted_text LIKE ? OR k.user_notes LIKE ? OR k.tags_json LIKE ?)"
        val lexWhere = if (clauses.isEmpty()) "WHERE $lexExtra" else "$whereSql AND $lexExtra"
        db.rawQuery(
            "SELECT k.id FROM knowledge_items k $lexWhere ORDER BY k.is_favorite DESC, k.updated_at DESC LIMIT ?",
            (params + listOf(like, like, like, like, like, limit.toString())).toTypedArray()
        ).use { c ->
            while (c.moveToNext()) lexIds.add(c.getLong(0))
        }

        val qVec = SemanticEngine.embedTextLocal(cleanQ)
        val semRanked = mutableListOf<Pair<Long, Double>>()
        val itemCache = mutableMapOf<Long, KnowledgeItem>()

        db.rawQuery(
            "SELECT k.*, e.vector_blob FROM knowledge_items k LEFT JOIN item_embeddings e ON e.item_id = k.id $whereSql",
            params.toTypedArray()
        ).use { c ->
            val blobIdx = c.getColumnIndex("vector_blob")
            while (c.moveToNext()) {
                val id = c.getLong(c.getColumnIndexOrThrow("id"))
                val item = cursorToItem(c, emptyList())
                itemCache[id] = item
                val blob = if (blobIdx >= 0 && !c.isNull(blobIdx)) c.getBlob(blobIdx) else null
                val vec = if (blob != null) SemanticEngine.unpackVector(blob) else SemanticEngine.embedTextLocal(item.title + "\n" + item.extractedText)
                val sim = SemanticEngine.cosineSimilarity(qVec, vec)
                if (sim >= 0.14) semRanked.add(id to sim)
            }
        }
        semRanked.sortByDescending { it.second }
        val fused = SemanticEngine.reciprocalRankFusion(lexIds, semRanked.take(limit))

        return fused.keys.sortedWith(
            compareByDescending<Long> { fused[it]?.rrfScore ?: 0.0 }
                .thenByDescending { if (itemCache[it]?.isFavorite == true) 1 else 0 }
                .thenByDescending { itemCache[it]?.updatedAt ?: 0L }
        ).take(limit).mapNotNull { id ->
            val base = itemCache[id] ?: return@mapNotNull null
            val f = fused[id]
            base.copy(
                tasks = fetchTasksForItem(db, id),
                matchMode = f?.matchMode,
                semanticScore = f?.semanticScore ?: 0.0
            )
        }
    }

    fun updateItem(
        itemId: Long,
        title: String? = null,
        userNotes: String? = null,
        collectionId: Long? = null,
        clearCollection: Boolean = false,
        isFavorite: Boolean? = null,
        isArchived: Boolean? = null
    ): KnowledgeItem? {
        val current = getItem(itemId) ?: return null
        val now = System.currentTimeMillis()
        val newTitle = title ?: current.title
        val newNotes = userNotes ?: current.userNotes
        val newCol = if (clearCollection) null else (collectionId ?: current.collectionId)
        val newFav = isFavorite ?: current.isFavorite
        val newArch = isArchived ?: current.isArchived

        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                if (newCol != null) put("collection_id", newCol) else putNull("collection_id")
                put("title", newTitle)
                put("user_notes", newNotes)
                put("is_favorite", if (newFav) 1 else 0)
                put("is_archived", if (newArch) 1 else 0)
                put("updated_at", now)
            }
            db.update("knowledge_items", cv, "id = ?", arrayOf(itemId.toString()))
            val tagsText = current.tags.joinToString(" ")
            upsertFtsRow(db, itemId, newTitle, current.detectedDomain, current.summary, newNotes, tagsText, current.extractedText)
            upsertEmbeddingRow(db, itemId, buildEmbSource(newTitle, current.detectedDomain, current.summary, newNotes, tagsText, current.extractedText), now)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return getItem(itemId)
    }

    fun deleteItem(itemId: Long): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        val rows = try {
            if (ftsEnabled) runCatching { db.delete("knowledge_fts", "item_id = ?", arrayOf(itemId.toString())) }
            val d = db.delete("knowledge_items", "id = ?", arrayOf(itemId.toString()))
            db.setTransactionSuccessful()
            d
        } finally {
            db.endTransaction()
        }
        return rows > 0
    }

    fun findRelatedItems(itemId: Long, limit: Int = 4): List<RelatedItem> {
        val anchor = getItem(itemId) ?: return emptyList()
        val anchorVec = readEmbedding(itemId) ?: SemanticEngine.embedTextLocal(anchor.title + "\n" + anchor.extractedText)
        val anchorPeople = anchor.structured.entities.people.toSet()
        val anchorTopics = anchor.structured.topics.map { it.lowercase() }.toSet()

        val others = listItems(limit = 200).filter { it.id != itemId }
        val scored = mutableListOf<Pair<Double, RelatedItem>>()
        for (other in others) {
            val otherVec = readEmbedding(other.id) ?: SemanticEngine.embedTextLocal(other.title + "\n" + other.extractedText)
            val sim = SemanticEngine.cosineSimilarity(anchorVec, otherVec)
            val sharedPeople = (anchorPeople intersect other.structured.entities.people.toSet()).sorted()
            val sharedTopics = (anchorTopics intersect other.structured.topics.map { it.lowercase() }.toSet()).sorted()
            val total = sim + 0.14 * sharedPeople.size + 0.08 * sharedTopics.size
            if (total < 0.16 && sharedPeople.isEmpty() && sharedTopics.isEmpty()) continue

            val reasons = buildList {
                if (sharedPeople.isNotEmpty()) add("Shared people: ${sharedPeople.take(2).joinToString(", ")}")
                if (sharedTopics.isNotEmpty()) add("Shared topics: ${sharedTopics.take(2).joinToString(", ")}")
                if (sim >= 0.18) add("Semantic: ${(sim * 100).toInt()}%")
            }
            scored.add(
                total to RelatedItem(
                    id = other.id,
                    title = other.title,
                    detectedDomain = other.detectedDomain,
                    inputKind = other.inputKind,
                    summary = other.summary.take(140),
                    reason = reasons.joinToString(" · ").ifEmpty { other.detectedDomain },
                    score = total
                )
            )
        }
        return scored.sortedByDescending { it.first }.take(limit).map { it.second }
    }

    fun listCollections(): List<CollectionInfo> {
        val out = mutableListOf<CollectionInfo>()
        readableDatabase.rawQuery(
            """
            SELECT c.id, c.name, c.color, COUNT(k.id) AS cnt
            FROM collections c
            LEFT JOIN knowledge_items k ON k.collection_id = c.id AND k.is_archived = 0
            GROUP BY c.id ORDER BY c.name COLLATE NOCASE ASC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(CollectionInfo(c.getLong(0), c.getString(1), c.getString(2), c.getInt(3)))
            }
        }
        return out
    }

    fun createCollection(name: String, color: String = "#8b5cf6"): CollectionInfo {
        val clean = name.trim().take(60)
        require(clean.isNotEmpty()) { "Collection name is required." }
        readableDatabase.rawQuery("SELECT id, name, color FROM collections WHERE LOWER(name) = LOWER(?)", arrayOf(clean)).use { c ->
            if (c.moveToFirst()) return CollectionInfo(c.getLong(0), c.getString(1), c.getString(2), 0)
        }
        val cv = ContentValues().apply {
            put("name", clean)
            put("color", color)
            put("created_at", System.currentTimeMillis())
        }
        val id = writableDatabase.insertOrThrow("collections", null, cv)
        return CollectionInfo(id, clean, color, 0)
    }

    fun listTasks(statusFilter: String = "all"): List<KnowledgeTask> {
        val where = if (statusFilter == "all") "" else "WHERE t.status = ?"
        val args = if (statusFilter == "all") emptyArray() else arrayOf(statusFilter)
        val out = mutableListOf<KnowledgeTask>()
        readableDatabase.rawQuery(
            """
            SELECT t.id, t.item_id, COALESCE(k.title, 'Manual Task'), t.title, t.priority, t.due_label, t.category, t.status, t.source_quote, t.updated_at
            FROM tasks t LEFT JOIN knowledge_items k ON k.id = t.item_id
            $where
            ORDER BY CASE t.status WHEN 'pending' THEN 0 ELSE 1 END,
                     CASE t.priority WHEN 'high' THEN 0 WHEN 'medium' THEN 1 ELSE 2 END,
                     t.updated_at DESC
            """.trimIndent(),
            args
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    KnowledgeTask(
                        id = c.getLong(0),
                        itemId = if (c.isNull(1)) null else c.getLong(1),
                        itemTitle = c.getString(2),
                        title = c.getString(3),
                        priority = c.getString(4),
                        dueLabel = c.getString(5),
                        category = c.getString(6),
                        status = c.getString(7),
                        sourceQuote = c.getString(8),
                        updatedAt = c.getLong(9)
                    )
                )
            }
        }
        return out
    }

    fun createTask(title: String, priority: String = "medium", dueLabel: String = "", itemId: Long? = null): KnowledgeTask {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            if (itemId != null) put("item_id", itemId) else putNull("item_id")
            put("title", title.trim())
            put("priority", priority)
            put("due_label", dueLabel.trim())
            put("category", "General")
            put("status", "pending")
            put("source_quote", "")
            put("created_at", now)
            put("updated_at", now)
        }
        val id = writableDatabase.insertOrThrow("tasks", null, cv)
        return listTasks("all").first { it.id == id }
    }

    fun updateTask(taskId: Long, title: String? = null, dueLabel: String? = null, status: String? = null, priority: String? = null): Boolean {
        val cur = listTasks("all").firstOrNull { it.id == taskId } ?: return false
        val cv = ContentValues().apply {
            put("title", title ?: cur.title)
            put("due_label", dueLabel ?: cur.dueLabel)
            put("status", status ?: cur.status)
            put("priority", priority ?: cur.priority)
            put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.update("tasks", cv, "id = ?", arrayOf(taskId.toString())) > 0
    }

    fun deleteTask(taskId: Long): Boolean =
        writableDatabase.delete("tasks", "id = ?", arrayOf(taskId.toString())) > 0

    fun findDuplicateTaskGroups(): List<List<KnowledgeTask>> {
        val normRegex = Regex("[^a-z0-9]+")
        return listTasks("pending")
            .groupBy { it.title.lowercase().replace(normRegex, " ").trim() }
            .filterKeys { it.isNotEmpty() }
            .values
            .filter { it.size > 1 }
            .toList()
    }

    fun mergeTasks(keepTaskId: Long, dropIds: List<Long>): Boolean {
        val all = listTasks("all")
        val keep = all.firstOrNull { it.id == keepTaskId } ?: return false
        val merging = all.filter { it.id in dropIds && it.id != keepTaskId }
        if (merging.isEmpty()) return true

        var due = keep.dueLabel
        val quotes = mutableListOf<String>().apply { if (keep.sourceQuote.isNotBlank()) add(keep.sourceQuote) }
        var prio = keep.priority
        val rank = mapOf("high" to 0, "medium" to 1, "low" to 2)

        for (m in merging) {
            if (due.isBlank() && m.dueLabel.isNotBlank()) due = m.dueLabel
            if (m.sourceQuote.isNotBlank() && m.sourceQuote !in quotes) quotes.add(m.sourceQuote)
            if ((rank[m.priority] ?: 1) < (rank[prio] ?: 1)) prio = m.priority
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("due_label", due)
                put("priority", prio)
                put("source_quote", quotes.joinToString(" | ").take(360))
                put("updated_at", System.currentTimeMillis())
            }
            db.update("tasks", cv, "id = ?", arrayOf(keepTaskId.toString()))
            for (dId in merging.map { it.id }) db.delete("tasks", "id = ?", arrayOf(dId.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return true
    }

    fun saveAskExchange(entry: AskEntry): AskEntry {
        val cv = ContentValues().apply {
            put("question", entry.question)
            put("answer", entry.answer)
            put("citations_json", VaultJson.encodeCitations(entry.citations))
            put("provider_used", entry.providerUsed)
            put("scope_label", entry.scopeLabel)
            put("created_at", System.currentTimeMillis())
        }
        val id = writableDatabase.insertOrThrow("ask_history", null, cv)
        return entry.copy(id = id)
    }

    fun listAskHistory(limit: Int = 20): List<AskEntry> {
        val out = mutableListOf<AskEntry>()
        readableDatabase.rawQuery(
            "SELECT id, question, answer, citations_json, provider_used, scope_label FROM ask_history ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    AskEntry(
                        id = c.getLong(0),
                        question = c.getString(1),
                        answer = c.getString(2),
                        citations = VaultJson.decodeCitations(c.getString(3)),
                        providerUsed = c.getString(4),
                        scopeLabel = c.getString(5)
                    )
                )
            }
        }
        return out.reversed()
    }

    fun clearAskHistory() {
        writableDatabase.delete("ask_history", null, null)
    }

    fun dashboardStats(): DashboardStats {
        val items = listItems(limit = 5000)
        val tasks = listTasks("all")
        return DashboardStats(
            totalItems = items.size,
            voiceSessions = items.count { it.inputKind == "voice" || it.inputKind == "audio" },
            pendingTasks = tasks.count { it.status == "pending" },
            completedTasks = tasks.count { it.status == "done" },
            highPriorityTasks = tasks.count { it.status == "pending" && it.priority == "high" },
            decisionsTracked = items.sumOf { it.structured.decisions.size }
        )
    }

    fun rebuildEmbeddings(): Int {
        val now = System.currentTimeMillis()
        val items = listItems(includeArchived = true, limit = 5000)
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (it in items) {
                val txt = buildEmbSource(it.title, it.detectedDomain, it.summary, it.userNotes, it.tags.joinToString(" "), it.extractedText)
                upsertEmbeddingRow(db, it.id, txt, now)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return items.size
    }

    fun embeddingCount(): Int {
        readableDatabase.rawQuery("SELECT COUNT(*) FROM item_embeddings", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun exportVaultJsonString(): String =
        VaultJson.exportVaultString(listCollections(), listItems(includeArchived = true, limit = 5000), listTasks("all"))

    fun importVaultJsonString(rawJson: String): VaultImportReport {
        val root = JSONObject(rawJson)
        require(root.optString("format").startsWith("mimir-vault")) { "Invalid vault format (expected mimir-vault-v1)." }

        var colAdded = 0
        val colMap = mutableMapOf<Long, Long>()
        val existingCols = listCollections().associateBy { it.name.lowercase() }.toMutableMap()
        val colsArr = root.optJSONArray("collections")
        if (colsArr != null) {
            for (i in 0 until colsArr.length()) {
                val c = colsArr.optJSONObject(i) ?: continue
                val name = c.optString("name", "").trim()
                if (name.isEmpty()) continue
                val match = existingCols[name.lowercase()]
                if (match != null) {
                    if (c.has("id")) colMap[c.optLong("id")] = match.id
                } else {
                    val created = createCollection(name, c.optString("color", "#8b5cf6"))
                    colAdded++
                    existingCols[name.lowercase()] = created
                    if (c.has("id")) colMap[c.optLong("id")] = created.id
                }
            }
        }

        val currentItems = listItems(includeArchived = true, limit = 5000)
        val existingHashes = currentItems.map { it.contentHash }.filter { it.isNotEmpty() }.toMutableSet()
        val existingFps = currentItems.map { it.title.trim().lowercase() to it.originalInput.trim().take(240) }.toMutableSet()

        var itemsAdded = 0
        var itemsSkipped = 0
        var tasksAdded = 0

        val itemsArr = root.optJSONArray("items")
        if (itemsArr != null) {
            for (i in 0 until itemsArr.length()) {
                val o = itemsArr.optJSONObject(i) ?: continue
                val title = o.optString("title", "Restored Item").trim().ifEmpty { "Restored Item" }
                val orig = o.optString("original_input", "")
                val ext = o.optString("extracted_text", "")
                val hash = o.optString("content_hash", "").ifEmpty { computeHash(title, orig, ext) }
                val fp = title.lowercase() to orig.trim().take(240)
                if (hash in existingHashes || fp in existingFps) {
                    itemsSkipped++
                    continue
                }
                val structured = VaultJson.decodeStructured(o.optJSONObject("structured")?.toString())
                val tags = VaultJson.jsonToStringList(o.optJSONArray("tags"))
                val tArr = o.optJSONArray("tasks")
                val drafts = buildList {
                    if (tArr != null) {
                        for (j in 0 until tArr.length()) {
                            val t = tArr.optJSONObject(j) ?: continue
                            val tt = t.optString("title", "").trim()
                            if (tt.isNotEmpty()) add(TaskDraft(tt, t.optString("priority", "medium"), t.optString("due_label", ""), t.optString("source_quote", "")))
                        }
                    }
                }
                val mappedCol = if (!o.isNull("collection_id")) colMap[o.optLong("collection_id")] else null
                val analysis = AnalysisResult(
                    title = title,
                    detectedDomain = o.optString("detected_domain", "General"),
                    summary = o.optString("summary", ""),
                    highlights = structured.highlights,
                    decisions = structured.decisions,
                    questions = structured.questions,
                    insights = structured.insights,
                    entities = structured.entities,
                    topics = structured.topics,
                    adaptiveItems = structured.adaptiveItems,
                    tasks = drafts,
                    tags = tags,
                    providerUsed = o.optString("provider_used", "restored")
                )
                val saved = saveKnowledgeItem(
                    analysis = analysis,
                    inputKind = o.optString("input_kind", "text"),
                    outputMode = o.optString("output_mode", "auto"),
                    sourceRef = o.optString("source_ref", "Restored Vault"),
                    originalInput = orig,
                    extractedText = ext,
                    collectionId = mappedCol,
                    userNotes = o.optString("user_notes", "")
                )
                if (o.optBoolean("is_favorite", false) || o.optBoolean("is_archived", false)) {
                    updateItem(saved.id, isFavorite = o.optBoolean("is_favorite", false), isArchived = o.optBoolean("is_archived", false))
                }
                existingHashes.add(hash)
                existingFps.add(fp)
                itemsAdded++
                tasksAdded += drafts.size
            }
        }
        return VaultImportReport(colAdded, itemsAdded, itemsSkipped, tasksAdded)
    }

    private fun readEmbedding(itemId: Long): FloatArray? {
        readableDatabase.rawQuery("SELECT vector_blob FROM item_embeddings WHERE item_id = ?", arrayOf(itemId.toString())).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) SemanticEngine.unpackVector(c.getBlob(0)) else null
        }
    }

    private fun fetchTasksForItem(db: SQLiteDatabase, itemId: Long): List<KnowledgeTask> {
        val out = mutableListOf<KnowledgeTask>()
        db.rawQuery(
            "SELECT id, item_id, title, priority, due_label, category, status, source_quote, updated_at FROM tasks WHERE item_id = ? ORDER BY status ASC, id ASC",
            arrayOf(itemId.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(KnowledgeTask(c.getLong(0), c.getLong(1), "", c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7), c.getLong(8)))
            }
        }
        return out
    }

    private fun cursorToItem(c: Cursor, tasks: List<KnowledgeTask>): KnowledgeItem {
        val colIdx = c.getColumnIndex("collection_id")
        return KnowledgeItem(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            collectionId = if (colIdx >= 0 && !c.isNull(colIdx)) c.getLong(colIdx) else null,
            contentHash = c.getString(c.getColumnIndexOrThrow("content_hash")),
            title = c.getString(c.getColumnIndexOrThrow("title")),
            inputKind = c.getString(c.getColumnIndexOrThrow("input_kind")),
            outputMode = c.getString(c.getColumnIndexOrThrow("output_mode")),
            detectedDomain = c.getString(c.getColumnIndexOrThrow("detected_domain")),
            sourceRef = c.getString(c.getColumnIndexOrThrow("source_ref")),
            originalInput = c.getString(c.getColumnIndexOrThrow("original_input")),
            extractedText = c.getString(c.getColumnIndexOrThrow("extracted_text")),
            summary = c.getString(c.getColumnIndexOrThrow("summary")),
            userNotes = c.getString(c.getColumnIndexOrThrow("user_notes")),
            structured = VaultJson.decodeStructured(c.getString(c.getColumnIndexOrThrow("structured_json"))),
            tags = VaultJson.decodeTags(c.getString(c.getColumnIndexOrThrow("tags_json"))),
            providerUsed = c.getString(c.getColumnIndexOrThrow("provider_used")),
            isFavorite = c.getInt(c.getColumnIndexOrThrow("is_favorite")) == 1,
            isArchived = c.getInt(c.getColumnIndexOrThrow("is_archived")) == 1,
            createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
            updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at")),
            tasks = tasks
        )
    }

    private fun upsertFtsRow(db: SQLiteDatabase, itemId: Long, title: String, domain: String, summary: String, notes: String, tagsText: String, extracted: String) {
        if (!ftsEnabled) return
        runCatching {
            db.delete("knowledge_fts", "item_id = ?", arrayOf(itemId.toString()))
            val cv = ContentValues().apply {
                put("item_id", itemId)
                put("title", title)
                put("detected_domain", domain)
                put("summary", summary)
                put("user_notes", notes)
                put("tags_text", tagsText)
                put("extracted_text", extracted)
            }
            db.insert("knowledge_fts", null, cv)
        }
    }

    private fun upsertEmbeddingRow(db: SQLiteDatabase, itemId: Long, sourceText: String, now: Long) {
        val vec = SemanticEngine.embedTextLocal(sourceText)
        val cv = ContentValues().apply {
            put("item_id", itemId)
            put("model", "local-subword-256")
            put("dims", vec.size)
            put("vector_blob", SemanticEngine.packVector(vec))
            put("updated_at", now)
        }
        db.insertWithOnConflict("item_embeddings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun buildEmbSource(title: String, domain: String, summary: String, notes: String, tagsText: String, extracted: String): String =
        listOf(title, domain, summary, tagsText, notes, extracted.take(8000)).filter { it.isNotBlank() }.joinToString("\n")

    private fun computeHash(title: String, orig: String, ext: String): String {
        val raw = "${title.trim()}\n${orig.trim()}\n${ext.trim().take(4000)}"
        return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(32)
    }

    companion object {
        const val DATABASE_NAME = "mimir_vault.db"
        const val DATABASE_VERSION = 1
    }
}
