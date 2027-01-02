package com.mimir.app.engine

import android.util.Base64
import com.mimir.app.model.AdaptiveItem
import com.mimir.app.model.AnalysisResult
import com.mimir.app.model.AskCitation
import com.mimir.app.model.AskEntry
import com.mimir.app.model.ExtractedEntities
import com.mimir.app.model.KnowledgeItem
import com.mimir.app.model.KnowledgeTask
import com.mimir.app.model.MimirSettings
import com.mimir.app.model.TaskDraft
import com.mimir.app.model.VaultJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object CloudAiClient {

    suspend fun analyzeHybrid(
        text: String,
        titleHint: String,
        inputKind: String,
        outputMode: String,
        settings: MimirSettings,
        imageBase64: String? = null,
        imageMime: String? = null,
        audioBase64: String? = null,
        audioMime: String? = null,
        sourceFilename: String = "audio.m4a"
    ): AnalysisResult = withContext(Dispatchers.IO) {
        val provider = settings.aiProvider.trim().lowercase()
        val apiKey = settings.apiKey.trim()
        val model = settings.modelName.trim()
        val ollamaUrl = settings.ollamaUrl.trim().trimEnd('/')

        var effectiveText = text
        if (inputKind == "audio" && audioBase64 != null && audioMime != null && provider in setOf("gemini", "openai") && apiKey.isNotEmpty()) {
            val transcribed = runCatching {
                transcribeAudioCloud(provider, apiKey, model, audioBase64, audioMime, sourceFilename)
            }.getOrDefault("")
            if (transcribed.isNotBlank()) effectiveText = transcribed
        }

        if (provider == "offline" || (provider in setOf("gemini", "openai") && apiKey.isEmpty())) {
            return@withContext IntelligenceEngine.analyzeTextOffline(effectiveText, titleHint, inputKind, outputMode)
        }

        val prompt = buildString {
            append("You are Mimir, an intelligent understanding engine. Return STRICT JSON only with keys: ")
            append("{\"title\":str,\"detected_domain\":str,\"summary\":str,\"highlights\":[str],\"decisions\":[str],")
            append("\"questions\":[str],\"insights\":[str],\"entities\":{\"people\":[str],\"dates\":[str],\"figures\":[str],\"links\":[str]},")
            append("\"topics\":[str],\"adaptive_items\":[{\"label\":str,\"detail\":str}],\"tasks\":[{\"title\":str,\"priority\":\"high|medium|low\",\"due_label\":str,\"source_quote\":str}],\"tags\":[str]}.\n")
            append("Output Style: $outputMode. Input Type: $inputKind. Title Hint: ${titleHint.ifBlank { "auto" }}.\n")
            append("CONTENT:\n${effectiveText.take(18000)}")
        }

        try {
            val (raw, label) = when (provider) {
                "gemini" -> callGeminiJson(apiKey, model.ifBlank { "gemini-2.5-flash" }, prompt, imageBase64, imageMime)
                "openai" -> callOpenAiJson(apiKey, model.ifBlank { "gpt-4o-mini" }, prompt, imageBase64, imageMime)
                "ollama" -> callOllama(ollamaUrl, model.ifBlank { "llama3.2" }, prompt, jsonMode = true)
                else -> "" to provider
            }
            val parsed = parseJsonBlock(raw)
            if (parsed != null && parsed.optString("summary").isNotBlank()) {
                return@withContext normalizeJsonAnalysis(parsed, titleHint, label, effectiveText)
            }
        } catch (_: Exception) {
        }

        val fallback = IntelligenceEngine.analyzeTextOffline(effectiveText, titleHint, inputKind, outputMode)
        fallback.copy(providerUsed = "offline-heuristic (AI fallback)", resolvedText = effectiveText)
    }

    suspend fun askHybrid(
        question: String,
        items: List<KnowledgeItem>,
        tasks: List<KnowledgeTask>,
        settings: MimirSettings,
        scopeLabel: String = "all"
    ): AskEntry = withContext(Dispatchers.IO) {
        val provider = settings.aiProvider.trim().lowercase()
        val apiKey = settings.apiKey.trim()
        val model = settings.modelName.trim()
        val ollamaUrl = settings.ollamaUrl.trim().trimEnd('/')

        val (relevant, fused) = IntelligenceEngine.rankForQuestion(question, items)
        val citations = relevant.map {
            AskCitation(
                itemId = it.id,
                title = it.title,
                domain = it.detectedDomain,
                matchMode = fused[it.id]?.matchMode ?: "context",
                excerpt = it.summary.ifBlank { it.extractedText }.take(180)
            )
        }

        if (provider != "offline" && (provider == "ollama" || apiKey.isNotEmpty())) {
            val ctx = relevant.joinToString("\n\n") {
                "[Source #${it.id}: ${it.title} (${it.detectedDomain})]\nSummary: ${it.summary}\nDecisions: ${it.structured.decisions}\nExcerpt: ${it.extractedText.take(1200)}"
            }
            val pending = tasks.filter { it.status == "pending" }.take(15).joinToString("\n") {
                "- ${it.title} (due: ${it.dueLabel.ifBlank { "none" }}, source #${it.itemId})"
            }
            val prompt = "Answer strictly from the user's saved knowledge, cite source titles, surface conflicts, and list pending tasks if relevant.\n\nQUESTION: $question\n\nSAVED KNOWLEDGE:\n$ctx\n\nPENDING TASKS:\n$pending"
            try {
                val (answer, used) = when (provider) {
                    "gemini" -> callGeminiText(apiKey, model.ifBlank { "gemini-2.5-flash" }, prompt)
                    "openai" -> callOpenAiText(apiKey, model.ifBlank { "gpt-4o-mini" }, prompt)
                    "ollama" -> callOllama(ollamaUrl, model.ifBlank { "llama3.2" }, prompt, jsonMode = false)
                    else -> "" to provider
                }
                if (answer.isNotBlank()) {
                    return@withContext AskEntry(
                        question = question,
                        answer = answer.trim(),
                        citations = citations,
                        providerUsed = used,
                        scopeLabel = scopeLabel
                    )
                }
            } catch (_: Exception) {
            }
        }
        IntelligenceEngine.askKnowledgeOffline(question, items, tasks, scopeLabel)
    }

    private fun transcribeAudioCloud(
        provider: String,
        apiKey: String,
        model: String,
        audioBase64: String,
        audioMime: String,
        filename: String
    ): String {
        if (provider == "gemini") {
            val m = model.ifBlank { "gemini-2.5-flash" }
            val parts = JSONArray()
                .put(JSONObject().put("text", "Transcribe this audio accurately into plain text, preserving names, dates, numbers, and action items."))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", audioMime).put("data", audioBase64)))
            val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts))).toString()
            val resp = postJson("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent?key=$apiKey", body)
            return JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text").trim()
        }
        if (provider == "openai") {
            val raw = Base64.decode(audioBase64, Base64.DEFAULT)
            val boundary = "----MimirBoundary${System.currentTimeMillis()}"
            val baos = ByteArrayOutputStream()
            fun writeStr(s: String) = baos.write(s.toByteArray(Charsets.UTF_8))
            writeStr("--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nwhisper-1\r\n")
            writeStr("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\nContent-Type: $audioMime\r\n\r\n")
            baos.write(raw)
            writeStr("\r\n--$boundary--\r\n")
            val conn = (URL("https://api.openai.com/v1/audio/transcriptions").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 20000
                readTimeout = 60000
                setRequestProperty("Authorization", "Bearer $apiKey")
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            val resp = try {
                conn.outputStream.use { it.write(baos.toByteArray()) }
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            return JSONObject(resp).optString("text", "").trim()
        }
        return ""
    }

    private fun callGeminiJson(apiKey: String, model: String, prompt: String, imgB64: String?, imgMime: String?): Pair<String, String> {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (imgB64 != null && imgMime != null) {
            parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", imgMime).put("data", imgB64)))
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            .toString()
        val resp = postJson("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey", body)
        val txt = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
        return txt to "gemini:$model"
    }

    private fun callGeminiText(apiKey: String, model: String, prompt: String): Pair<String, String> {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .toString()
        val resp = postJson("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey", body)
        val txt = JSONObject(resp).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
        return txt to "gemini:$model"
    }

    private fun callOpenAiJson(apiKey: String, model: String, prompt: String, imgB64: String?, imgMime: String?): Pair<String, String> {
        val content: Any = if (imgB64 != null && imgMime != null) {
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", prompt))
                .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:$imgMime;base64,$imgB64")))
        } else prompt
        val body = JSONObject()
            .put("model", model)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
            .toString()
        val resp = postJson("https://api.openai.com/v1/chat/completions", body, mapOf("Authorization" to "Bearer $apiKey"))
        val txt = JSONObject(resp).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        return txt to "openai:$model"
    }

    private fun callOpenAiText(apiKey: String, model: String, prompt: String): Pair<String, String> {
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            .toString()
        val resp = postJson("https://api.openai.com/v1/chat/completions", body, mapOf("Authorization" to "Bearer $apiKey"))
        val txt = JSONObject(resp).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        return txt to "openai:$model"
    }

    private fun callOllama(baseUrl: String, model: String, prompt: String, jsonMode: Boolean): Pair<String, String> {
        val body = JSONObject()
            .put("model", model)
            .put("prompt", prompt)
            .put("stream", false)
            .apply { if (jsonMode) put("format", "json") }
            .toString()
        val resp = postJson("$baseUrl/api/generate", body)
        return JSONObject(resp).optString("response", "") to "ollama:$model"
    }

    private fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap()): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20000
            readTimeout = 45000
            setRequestProperty("Content-Type", "application/json")
            for ((k, v) in headers) setRequestProperty(k, v)
        }
        return try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun parseJsonBlock(raw: String): JSONObject? {
        val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        runCatching { return JSONObject(cleaned) }
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start >= 0 && end > start) {
            runCatching { return JSONObject(cleaned.substring(start, end + 1)) }
        }
        return null
    }

    private fun normalizeJsonAnalysis(parsed: JSONObject, titleHint: String, providerUsed: String, effectiveText: String): AnalysisResult {
        val entObj = parsed.optJSONObject("entities")
        val entities = ExtractedEntities(
            people = VaultJson.jsonToStringList(entObj?.optJSONArray("people")).take(8),
            dates = VaultJson.jsonToStringList(entObj?.optJSONArray("dates")).take(8),
            figures = VaultJson.jsonToStringList(entObj?.optJSONArray("figures")).take(8),
            links = VaultJson.jsonToStringList(entObj?.optJSONArray("links")).take(6)
        )
        val adaptiveArr = parsed.optJSONArray("adaptive_items")
        val adaptive = buildList {
            if (adaptiveArr != null) {
                for (i in 0 until minOf(8, adaptiveArr.length())) {
                    val o = adaptiveArr.optJSONObject(i) ?: continue
                    add(AdaptiveItem(o.optString("label", "Note"), o.optString("detail", "")))
                }
            }
        }
        val tasksArr = parsed.optJSONArray("tasks")
        val tasks = buildList {
            if (tasksArr != null) {
                for (i in 0 until minOf(12, tasksArr.length())) {
                    val o = tasksArr.optJSONObject(i) ?: continue
                    val tt = o.optString("title", "").trim()
                    if (tt.isEmpty()) continue
                    val p = o.optString("priority", "medium").lowercase().let { if (it in setOf("high", "medium", "low")) it else "medium" }
                    add(TaskDraft(tt, p, o.optString("due_label", ""), o.optString("source_quote", "")))
                }
            }
        }
        return AnalysisResult(
            title = parsed.optString("title").ifBlank { titleHint }.ifBlank { "Analyzed Note" }.take(100),
            detectedDomain = parsed.optString("detected_domain").ifBlank { "General" },
            summary = parsed.optString("summary", ""),
            highlights = VaultJson.jsonToStringList(parsed.optJSONArray("highlights")).take(8),
            decisions = VaultJson.jsonToStringList(parsed.optJSONArray("decisions")).take(6),
            questions = VaultJson.jsonToStringList(parsed.optJSONArray("questions")).take(6),
            insights = VaultJson.jsonToStringList(parsed.optJSONArray("insights")).take(6),
            entities = entities,
            topics = VaultJson.jsonToStringList(parsed.optJSONArray("topics")).take(6),
            adaptiveItems = adaptive,
            tasks = tasks,
            tags = VaultJson.jsonToStringList(parsed.optJSONArray("tags")).take(6).map { it.lowercase().replace(" ", "-") },
            providerUsed = providerUsed,
            resolvedText = effectiveText
        )
    }
}
