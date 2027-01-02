package com.mimir.app.model

import org.json.JSONArray
import org.json.JSONObject

object VaultJson {

    fun encodeStructured(payload: StructuredPayload): String {
        val obj = JSONObject()
        obj.put("highlights", JSONArray(payload.highlights))
        obj.put("decisions", JSONArray(payload.decisions))
        obj.put("questions", JSONArray(payload.questions))
        obj.put("insights", JSONArray(payload.insights))
        obj.put("topics", JSONArray(payload.topics))

        val ent = JSONObject()
        ent.put("people", JSONArray(payload.entities.people))
        ent.put("dates", JSONArray(payload.entities.dates))
        ent.put("figures", JSONArray(payload.entities.figures))
        ent.put("links", JSONArray(payload.entities.links))
        obj.put("entities", ent)

        val adaptiveArr = JSONArray()
        for (a in payload.adaptiveItems) {
            adaptiveArr.put(JSONObject().put("label", a.label).put("detail", a.detail))
        }
        obj.put("adaptive_items", adaptiveArr)
        return obj.toString()
    }

    fun decodeStructured(raw: String?): StructuredPayload {
        if (raw.isNullOrBlank()) return StructuredPayload()
        return try {
            val obj = JSONObject(raw)
            val entObj = obj.optJSONObject("entities")
            val entities = ExtractedEntities(
                people = jsonToStringList(entObj?.optJSONArray("people")),
                dates = jsonToStringList(entObj?.optJSONArray("dates")),
                figures = jsonToStringList(entObj?.optJSONArray("figures")),
                links = jsonToStringList(entObj?.optJSONArray("links"))
            )
            val adaptiveArr = obj.optJSONArray("adaptive_items")
            val adaptive = buildList {
                if (adaptiveArr != null) {
                    for (i in 0 until adaptiveArr.length()) {
                        val entry = adaptiveArr.optJSONObject(i) ?: continue
                        add(AdaptiveItem(entry.optString("label", "Note"), entry.optString("detail", "")))
                    }
                }
            }
            StructuredPayload(
                highlights = jsonToStringList(obj.optJSONArray("highlights")),
                decisions = jsonToStringList(obj.optJSONArray("decisions")),
                questions = jsonToStringList(obj.optJSONArray("questions")),
                insights = jsonToStringList(obj.optJSONArray("insights")),
                entities = entities,
                topics = jsonToStringList(obj.optJSONArray("topics")),
                adaptiveItems = adaptive
            )
        } catch (_: Exception) {
            StructuredPayload()
        }
    }

    fun encodeTags(tags: List<String>): String = JSONArray(tags).toString()

    fun decodeTags(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            jsonToStringList(JSONArray(raw))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encodeCitations(citations: List<AskCitation>): String {
        val arr = JSONArray()
        for (c in citations) {
            arr.put(
                JSONObject()
                    .put("item_id", c.itemId)
                    .put("title", c.title)
                    .put("domain", c.domain)
                    .put("match_mode", c.matchMode)
                    .put("excerpt", c.excerpt)
            )
        }
        return arr.toString()
    }

    fun decodeCitations(raw: String?): List<AskCitation> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        AskCitation(
                            itemId = o.optLong("item_id"),
                            title = o.optString("title"),
                            domain = o.optString("domain", "General"),
                            matchMode = o.optString("match_mode", "context"),
                            excerpt = o.optString("excerpt", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun exportVaultString(
        collections: List<CollectionInfo>,
        items: List<KnowledgeItem>,
        tasks: List<KnowledgeTask>
    ): String {
        val root = JSONObject()
        root.put("format", "mimir-vault-v1")
        root.put("exported_at", System.currentTimeMillis())

        val colArr = JSONArray()
        for (c in collections) {
            colArr.put(JSONObject().put("id", c.id).put("name", c.name).put("color", c.color))
        }
        root.put("collections", colArr)

        val itemsArr = JSONArray()
        for (it in items) {
            val obj = JSONObject()
            obj.put("id", it.id)
            obj.put("collection_id", it.collectionId ?: JSONObject.NULL)
            obj.put("content_hash", it.contentHash)
            obj.put("title", it.title)
            obj.put("input_kind", it.inputKind)
            obj.put("output_mode", it.outputMode)
            obj.put("detected_domain", it.detectedDomain)
            obj.put("source_ref", it.sourceRef)
            obj.put("original_input", it.originalInput)
            obj.put("extracted_text", it.extractedText)
            obj.put("summary", it.summary)
            obj.put("user_notes", it.userNotes)
            obj.put("structured", JSONObject(encodeStructured(it.structured)))
            obj.put("tags", JSONArray(it.tags))
            obj.put("provider_used", it.providerUsed)
            obj.put("is_favorite", it.isFavorite)
            obj.put("is_archived", it.isArchived)
            val tArr = JSONArray()
            for (t in it.tasks) {
                tArr.put(
                    JSONObject()
                        .put("title", t.title)
                        .put("priority", t.priority)
                        .put("due_label", t.dueLabel)
                        .put("category", t.category)
                        .put("status", t.status)
                        .put("source_quote", t.sourceQuote)
                )
            }
            obj.put("tasks", tArr)
            itemsArr.put(obj)
        }
        root.put("items", itemsArr)

        val tasksArr = JSONArray()
        for (t in tasks) {
            tasksArr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("item_id", t.itemId ?: JSONObject.NULL)
                    .put("title", t.title)
                    .put("priority", t.priority)
                    .put("due_label", t.dueLabel)
                    .put("category", t.category)
                    .put("status", t.status)
                    .put("source_quote", t.sourceQuote)
            )
        }
        root.put("tasks", tasksArr)
        return root.toString(2)
    }

    fun jsonToStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) add(s)
            }
        }
    }
}
