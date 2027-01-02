package com.mimir.app.engine

import com.mimir.app.model.AdaptiveItem
import com.mimir.app.model.AnalysisResult
import com.mimir.app.model.AskCitation
import com.mimir.app.model.AskEntry
import com.mimir.app.model.ExtractedEntities
import com.mimir.app.model.KnowledgeItem
import com.mimir.app.model.KnowledgeTask
import com.mimir.app.model.LivePreviewResult
import com.mimir.app.model.TaskDraft

object IntelligenceEngine {

    private val deadlinePattern = Regex(
        "\\b(?:by|before|on|due|until|till)\\s+(" +
            "today|tomorrow|tonight|this\\s+(?:week|weekend|evening|friday|monday|tuesday|wednesday|thursday|saturday|sunday)|" +
            "next\\s+(?:week|month|monday|tuesday|wednesday|thursday|friday|saturday|sunday)|" +
            "monday|tuesday|wednesday|thursday|friday|saturday|sunday|" +
            "eod|eow|\\d{1,2}[/-]\\d{1,2}(?:[/-]\\d{2,4})?|" +
            "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\s+\\d{1,2}" +
            ")\\b",
        RegexOption.IGNORE_CASE
    )

    private val taskLeadPattern = Regex(
        "^(?:(?:first|then|next|also|finally|please)[,:]?|" +
            "remember\\s+to|make\\s+sure\\s+to|don't\\s+forget\\s+to|" +
            "i\\s+(?:need\\s+to|should(?:\\s+also)?|must|have\\s+to|will|want\\s+to|gotta)|" +
            "we\\s+(?:need\\s+to|should|must|have\\s+to|will)|" +
            "todo:?|action:?|task:?)\\s+",
        RegexOption.IGNORE_CASE
    )

    private val actionVerbs = setOf(
        "fix", "test", "finish", "complete", "build", "create", "review", "ask", "send", "email",
        "call", "check", "update", "deploy", "ship", "write", "prepare", "schedule", "verify",
        "install", "design", "refactor", "submit", "buy", "book", "clean", "add", "remove", "resolve", "pay"
    )

    private val decisionCues = listOf(
        "decided", "agreed", "confirmed", "approved", "finalized", "settled on", "will use",
        "chosen", "going with", "we will", "conclusion", "resolved to"
    )

    private val stopWords = setOf(
        "about", "above", "after", "again", "against", "because", "before", "being", "below",
        "between", "could", "doing", "during", "first", "found", "great", "having", "however",
        "important", "might", "other", "really", "should", "since", "something", "their", "there",
        "these", "thing", "think", "those", "through", "today", "tomorrow", "under", "until",
        "using", "where", "which", "while", "would", "sunday", "monday", "tuesday", "wednesday",
        "thursday", "friday", "saturday", "finish", "design", "review"
    )

    private val capitalizedSkip = setOf(
        "First", "Then", "Next", "Also", "Finally", "Please", "Today", "Tomorrow", "Sunday",
        "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "January", "February",
        "March", "April", "May", "June", "July", "August", "September", "October", "November",
        "December", "The", "This", "That", "There", "Here", "When", "Where", "What", "Note",
        "Action", "Topic", "Summary", "Android", "Windows", "Linux", "Python", "FastAPI"
    )

    fun splitSentences(text: String): List<String> {
        val normalized = text.replace("\r\n", "\n").replace("\r", "\n").trim()
        if (normalized.isEmpty()) return emptyList()
        val rawLines = normalized.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val bulletPrefix = Regex("^[-*•\\d.)]+\\s+")
        val sentenceSplit = Regex("(?<=[.!?])\\s+")
        val out = mutableListOf<String>()
        for (line in rawLines) {
            val stripped = line.replace(bulletPrefix, "").trim()
            for (part in stripped.split(sentenceSplit)) {
                val p = part.trim()
                if (p.length >= 3) out.add(p)
            }
        }
        return out
    }

    fun detectDomain(text: String, inputKind: String): String {
        val low = text.lowercase()
        return when {
            listOf("meeting", "agenda", "minutes", "stakeholder", "sprint", "standup", "decision").any { it in low } -> "Meeting"
            listOf("lecture", "chapter", "theorem", "definition", "exam", "syllabus", "professor").any { it in low } -> "Lecture"
            listOf("abstract", "methodology", "hypothesis", "experiment", "limitation", "dataset", "citation").any { it in low } -> "Research"
            listOf("step 1", "step-by-step", "tutorial", "install", "how to", "command").any { it in low } -> "Tutorial"
            listOf("brainstorm", "idea", "what if", "opportunity", "roadmap", "concept").any { it in low } -> "Brainstorm"
            listOf("revenue", "budget", "invoice", "quarterly", "kpi", "proposal", "contract", "statement").any { it in low } -> "Business Document"
            inputKind == "conversation" -> "Discussion"
            inputKind == "voice" || inputKind == "audio" -> "Voice & Audio"
            else -> "General"
        }
    }

    fun extractEntities(text: String): ExtractedEntities {
        val people = mutableListOf<String>()
        val p1 = Regex("\\b(?:[Aa]sk|[Ee]mail|[Cc]all|[Mm]essage|[Tt]ell|[Ww]ith|[Ff]rom|[Aa]ssign(?:ed)?\\s+to)\\s+([A-Z][a-z]{2,20})\\b")
        val p2 = Regex("\\b([A-Z][a-z]{2,18})\\s+(?:said|noted|agreed|confirmed|mentioned|reviewed|checked)\\b")
        for (m in p1.findAll(text)) {
            val cand = m.groupValues[1]
            if (cand !in capitalizedSkip && cand !in people) people.add(cand)
        }
        for (m in p2.findAll(text)) {
            val cand = m.groupValues[1]
            if (cand !in capitalizedSkip && cand !in people) people.add(cand)
        }

        val dates = mutableListOf<String>()
        for (m in deadlinePattern.findAll(text)) {
            val d = m.groupValues[1].trim()
            if (d !in dates) dates.add(d)
        }
        val dayRegex = Regex("\\b(?:Monday|Tuesday|Wednesday|Thursday|Friday|Saturday|Sunday|Tomorrow|Today)\\b", RegexOption.IGNORE_CASE)
        for (m in dayRegex.findAll(text)) {
            val cap = m.value.lowercase().replaceFirstChar { it.uppercase() }
            if (cap !in dates) dates.add(cap)
        }

        val figRegex = Regex("(?:[$₹€£]\\s?\\d[\\d,]*(?:\\.\\d+)?|\\b\\d+(?:\\.\\d+)?%)")
        val figures = figRegex.findAll(text).map { it.value.trim() }.distinct().take(8).toList()

        val urlRegex = Regex("https?://[^\\s)>]+")
        val links = urlRegex.findAll(text).map { it.value }.distinct().take(6).toList()

        return ExtractedEntities(
            people = people.take(8),
            dates = dates.take(8),
            figures = figures,
            links = links
        )
    }

    private fun extractTopics(text: String, domain: String): List<String> {
        val wordRegex = Regex("\\b[A-Za-z][A-Za-z0-9_-]{3,22}\\b")
        val counts = mutableMapOf<String, Int>()
        val display = mutableMapOf<String, String>()
        for (m in wordRegex.findAll(text)) {
            val w = m.value
            val lw = w.lowercase()
            if (lw in stopWords || lw in actionVerbs) continue
            val sc = if (w[0].isUpperCase()) 2 else 1
            counts[lw] = (counts[lw] ?: 0) + sc
            display.putIfAbsent(lw, w)
        }
        val topics = counts.entries.sortedByDescending { it.value }.take(5).mapNotNull { display[it.key] }.toMutableList()
        if (domain != "General" && domain !in topics) topics.add(domain)
        return topics.take(6)
    }

    private fun extractTaskFromSentence(sentence: String): TaskDraft? {
        val clean = sentence.trimEnd('.', '!').trim()
        if (clean.isEmpty() || clean.endsWith("?")) return null

        val dueMatch = deadlinePattern.find(clean)
        val dueLabel = dueMatch?.groupValues?.getOrNull(1)?.trim()?.lowercase()?.replaceFirstChar { it.uppercase() } ?: ""

        val leadMatch = taskLeadPattern.find(clean)
        val candidate = if (leadMatch != null) clean.substring(leadMatch.range.last + 1).trim() else clean
        val firstWord = candidate.substringBefore(" ").lowercase().trim(',', ':')
        val hasIntent = (leadMatch != null) || (firstWord in actionVerbs) || dueLabel.isNotEmpty()
        if (!hasIntent || candidate.length < 4) return null

        val taskTitle = candidate.replaceFirstChar { it.uppercase() }.take(160)
        val lowClean = clean.lowercase()
        val priority = if (
            dueMatch != null && listOf("urgent", "asap", "critical", "immediately", "first", "must", "by ").any { it in lowClean }
        ) {
            "high"
        } else if (listOf("urgent", "critical", "asap", "must", "first").any { it in lowClean }) {
            "high"
        } else {
            "medium"
        }

        return TaskDraft(
            title = taskTitle,
            priority = priority,
            dueLabel = dueLabel,
            sourceQuote = sentence.take(240)
        )
    }

    fun quickLivePreview(transcript: String): LivePreviewResult {
        val sentences = splitSentences(transcript)
        val tasks = mutableListOf<TaskDraft>()
        val seen = mutableSetOf<String>()
        for (s in sentences) {
            val t = extractTaskFromSentence(s)
            if (t != null && seen.add(t.title.lowercase())) {
                tasks.add(t)
            }
        }
        return LivePreviewResult(
            wordCount = transcript.trim().split(Regex("\\s+")).count { it.isNotEmpty() },
            tasks = tasks.take(8),
            entities = extractEntities(transcript),
            questions = sentences.filter { it.endsWith("?") }.take(5)
        )
    }

    fun analyzeTextOffline(
        text: String,
        titleHint: String = "",
        inputKind: String = "text",
        outputMode: String = "auto"
    ): AnalysisResult {
        val sentences = splitSentences(text)
        val domain = detectDomain(text, inputKind)
        val topics = extractTopics(text, domain)
        val entities = extractEntities(text)

        val tasks = mutableListOf<TaskDraft>()
        val seenTasks = mutableSetOf<String>()
        val decisions = mutableListOf<String>()
        val questions = mutableListOf<String>()

        for (s in sentences) {
            val low = s.lowercase()
            if (s.endsWith("?") || listOf("open question", "unclear", "tbd", "need clarity").any { it in low }) {
                questions.add(s)
            }
            if (decisionCues.any { it in low }) {
                decisions.add(s)
            }
            val t = extractTaskFromSentence(s)
            if (t != null && seenTasks.add(t.title.lowercase())) {
                tasks.add(t)
            }
        }

        val scored = sentences.mapIndexed { idx, s ->
            var sc = 0
            if (idx == 0) sc += 2
            if (s.any { it.isDigit() }) sc += 2
            if (decisionCues.any { it in s.lowercase() }) sc += 3
            if (entities.people.any { it in s }) sc += 2
            if (s.length in 20..220) sc += 1
            Triple(sc, -idx, s)
        }.sortedWith(compareByDescending<Triple<Int, Int, String>> { it.first }.thenByDescending { it.second })

        val highlights = scored.map { it.third }.distinct().take(6)
        val summaryParts = if (outputMode == "quick_summary") {
            highlights.ifEmpty { sentences }.take(2)
        } else {
            highlights.ifEmpty { sentences }.take(3)
        }
        val summary = summaryParts.joinToString(" ").trim().ifEmpty {
            text.trim().take(280).ifEmpty { "Saved item ready for review." }
        }

        val insights = mutableListOf<String>()
        if (tasks.isNotEmpty()) {
            val dated = tasks.firstOrNull { it.dueLabel.isNotEmpty() }
            if (dated != null) {
                insights.add("${tasks.size} action item(s) identified, with deadline cue: ${dated.dueLabel}.")
            } else {
                insights.add("${tasks.size} concrete action item(s) extracted for follow-up.")
            }
        }
        if (decisions.isNotEmpty()) insights.add("${decisions.size} decision/agreement statement(s) captured.")
        if (questions.isNotEmpty()) insights.add("${questions.size} unresolved question(s) flagged for follow-up.")
        if (entities.people.isNotEmpty()) insights.add("Key people referenced: ${entities.people.joinToString(", ")}.")
        if (insights.isEmpty() && topics.isNotEmpty()) insights.add("Primary focus areas detected: ${topics.take(4).joinToString(", ")}.")

        val adaptive = mutableListOf<AdaptiveItem>()
        if (domain == "Lecture" || outputMode == "study_flashcards") {
            highlights.take(4).forEachIndexed { i, h ->
                adaptive.add(AdaptiveItem("Study Card ${i + 1}", h))
            }
        } else if (domain == "Tutorial") {
            sentences.take(6).forEachIndexed { i, s ->
                adaptive.add(AdaptiveItem("Step ${i + 1}", s))
            }
        }

        val rawTitle = titleHint.trim()
        val resolvedTitle = if (rawTitle.isNotEmpty() && rawTitle.lowercase() !in setOf("untitled", "voice session", "new note")) {
            rawTitle
        } else if (topics.isNotEmpty()) {
            val lead = topics.first()
            if (domain != "General") "$lead · $domain" else "$lead Notes"
        } else if (sentences.isNotEmpty()) {
            sentences.first().take(56).trimEnd('.', ',', '!', '?')
        } else {
            "Captured Knowledge"
        }

        return AnalysisResult(
            title = resolvedTitle.take(100),
            detectedDomain = domain,
            summary = summary,
            highlights = highlights,
            decisions = decisions,
            questions = questions,
            insights = insights,
            entities = entities,
            topics = topics,
            adaptiveItems = adaptive,
            tasks = tasks,
            tags = topics.take(5).map { it.lowercase().replace(" ", "-") },
            providerUsed = "offline-heuristic",
            resolvedText = text
        )
    }

    fun rankForQuestion(question: String, items: List<KnowledgeItem>): Pair<List<KnowledgeItem>, Map<Long, FusionEntry>> {
        val stopQ = setOf("what", "where", "when", "which", "about", "this", "that", "have", "with", "from", "show", "give", "were", "made", "still")
        val qTokens = Regex("\\b[A-Za-z0-9]{2,20}\\b").findAll(question)
            .map { it.value.lowercase() }
            .filter { it !in stopQ }
            .toSet()

        val qVec = SemanticEngine.embedTextLocal(question)
        val lexScored = mutableListOf<Pair<Long, Int>>()
        val semScored = mutableListOf<Pair<Long, Double>>()
        val byId = items.associateBy { it.id }

        for (item in items) {
            val haystack = listOf(item.title, item.summary, item.extractedText, item.userNotes, item.tags.joinToString(" "))
                .joinToString(" ")
                .lowercase()
            val overlap = qTokens.count { it in haystack }
            if (overlap > 0) lexScored.add(item.id to overlap)

            val sim = SemanticEngine.cosineSimilarity(qVec, SemanticEngine.embedTextLocal(haystack.take(6000)))
            if (sim >= 0.10) semScored.add(item.id to sim)
        }

        lexScored.sortByDescending { it.second }
        semScored.sortByDescending { it.second }
        val fused = SemanticEngine.reciprocalRankFusion(lexScored.map { it.first }, semScored)

        val relevant = if (fused.isNotEmpty()) {
            fused.keys.sortedWith(
                compareByDescending<Long> { fused[it]?.rrfScore ?: 0.0 }
                    .thenByDescending { byId[it]?.updatedAt ?: 0L }
            ).take(6).mapNotNull { byId[it] }
        } else {
            items.sortedByDescending { it.updatedAt }.take(5)
        }
        return relevant to fused
    }

    fun askKnowledgeOffline(
        question: String,
        items: List<KnowledgeItem>,
        tasks: List<KnowledgeTask>,
        scopeLabel: String = "all"
    ): AskEntry {
        val (relevant, fused) = rankForQuestion(question, items)
        val citations = relevant.map {
            AskCitation(
                itemId = it.id,
                title = it.title,
                domain = it.detectedDomain,
                matchMode = fused[it.id]?.matchMode ?: "context",
                excerpt = it.summary.ifBlank { it.extractedText }.take(180)
            )
        }

        if (relevant.isEmpty() && tasks.isEmpty()) {
            return AskEntry(
                question = question,
                answer = "Your knowledge library is empty right now. Record a voice note or add a file in Capture first.",
                citations = emptyList(),
                providerUsed = "offline-heuristic",
                scopeLabel = scopeLabel
            )
        }

        val lines = mutableListOf<String>()
        val decisions = mutableListOf<String>()
        val questions = mutableListOf<String>()
        for (it in relevant) {
            it.structured.decisions.forEach { d -> decisions.add("$d — [${it.title}]") }
            it.structured.questions.forEach { q -> questions.add("$q — [${it.title}]") }
        }

        val stopQ = setOf("what", "where", "when", "which", "about", "this", "that", "have", "with", "from", "show", "give")
        val qTokens = Regex("\\b[A-Za-z0-9]{2,20}\\b").findAll(question).map { it.value.lowercase() }.filter { it !in stopQ }.toSet()
        val pendingMatching = tasks.filter { t ->
            t.status == "pending" && (
                qTokens.isEmpty() ||
                    "pending" in question.lowercase() ||
                    "task" in question.lowercase() ||
                    qTokens.any { tok -> tok in t.title.lowercase() || tok in t.itemTitle.lowercase() }
                )
        }

        if ("pending" in question.lowercase() || "task" in question.lowercase() || pendingMatching.isNotEmpty()) {
            if (pendingMatching.isNotEmpty()) {
                lines.add("Pending Actions:")
                pendingMatching.take(6).forEach { t ->
                    val due = if (t.dueLabel.isNotBlank()) " (Due: ${t.dueLabel})" else ""
                    lines.add("• ${t.title}$due — from ${t.itemTitle}")
                }
            }
        }

        if (decisions.isNotEmpty()) {
            lines.add("\nDecisions & Agreements Found:")
            decisions.take(5).forEach { lines.add("• $it") }
        }

        if (relevant.size >= 2) {
            val conflicts = detectCrossDocConflicts(relevant)
            if (conflicts.isNotEmpty()) {
                lines.add("\nPotential Conflicts / Differences Detected:")
                conflicts.forEach { lines.add("• $it") }
            }
        }

        if (questions.isNotEmpty()) {
            lines.add("\nOpen Questions / Unresolved:")
            questions.take(4).forEach { lines.add("• $it") }
        }

        lines.add("\nMost Relevant Saved Sources:")
        relevant.take(4).forEach { it ->
            lines.add("• ${it.title} (${it.detectedDomain}): ${it.summary.take(160)}")
        }

        return AskEntry(
            question = question,
            answer = lines.joinToString("\n").trim(),
            citations = citations,
            providerUsed = "offline-heuristic",
            scopeLabel = scopeLabel
        )
    }

    private fun detectCrossDocConflicts(items: List<KnowledgeItem>): List<String> {
        val notes = mutableListOf<String>()
        val figs = items.mapNotNull { it ->
            val set = it.structured.entities.figures.toSet()
            if (set.isNotEmpty()) it.title to set else null
        }
        if (figs.size >= 2 && figs[0].second != figs[1].second) {
            notes.add(
                "Different figures reported across sources: ${figs[0].second.sorted().joinToString(", ")} in ${figs[0].first} vs ${figs[1].second.sorted().joinToString(", ")} in ${figs[1].first}."
            )
        }
        val pos = items.firstOrNull { item ->
            val low = item.extractedText.lowercase()
            listOf("approved", "use sqlite", "local-first").any { it in low }
        }
        val neg = items.firstOrNull { item ->
            val low = item.extractedText.lowercase()
            listOf("rejected", "cloud only", "cancelled", "dropped").any { it in low }
        }
        if (pos != null && neg != null) {
            notes.add("Potentially contrasting statements between ${pos.title} and ${neg.title} — verify original sources.")
        }
        return notes
    }
}
