package com.mimir.app.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class FusionEntry(
    val rrfScore: Double,
    val semanticScore: Double,
    val matchMode: String
)

object SemanticEngine {
    const val VECTOR_DIM = 256

    private val conceptGroups: Map<String, List<String>> = mapOf(
        "concept_power" to listOf("electricity", "electric", "power", "utility", "kwh", "watt", "energy", "grid"),
        "concept_bill" to listOf("bill", "invoice", "receipt", "statement", "charge", "fee", "payment", "paid"),
        "concept_budget" to listOf("budget", "cost", "price", "quote", "expense", "pricing", "spend", "estimate", "salary"),
        "concept_warranty" to listOf("warranty", "guarantee", "coverage", "protection", "care", "service", "repair"),
        "concept_deadline" to listOf("deadline", "due", "schedule", "timeline", "milestone", "by", "before", "target"),
        "concept_meeting" to listOf("meeting", "call", "standup", "sync", "agenda", "minutes", "discussion", "session"),
        "concept_decision" to listOf("decide", "decided", "decision", "agree", "agreed", "approved", "confirm", "confirmed", "conclude"),
        "concept_task" to listOf("task", "todo", "action", "follow", "assign", "complete", "finish", "fix", "test", "ship"),
        "concept_doc" to listOf("document", "pdf", "report", "paper", "notes", "summary", "spec", "contract", "form"),
        "concept_id" to listOf("registration", "license", "serial", "account", "reference", "policy", "number", "code"),
        "concept_person" to listOf("ask", "review", "owner", "manager", "team", "engineer", "client", "vendor")
    )

    private val synonymToConcept: Map<String, String> = buildMap {
        for ((concept, words) in conceptGroups) {
            for (word in words) {
                put(word, concept)
            }
        }
    }

    private val tokenRegex = Regex("[a-z0-9]{2,24}")

    private fun normalizeToken(tok: String): String {
        val low = tok.lowercase()
        val suffixes = listOf("ings", "ing", "tion", "ed", "es", "s")
        for (suf in suffixes) {
            if (low.length > 4 && low.endsWith(suf)) {
                return low.dropLast(suf.length)
            }
        }
        return low
    }

    private fun hashFeature(feature: String, dims: Int = VECTOR_DIM): Pair<Int, Float> {
        val digest = MessageDigest.getInstance("SHA-256").digest(feature.toByteArray(Charsets.UTF_8))
        val rawInt = ((digest[0].toInt() and 0xFF)) or
            ((digest[1].toInt() and 0xFF) shl 8) or
            ((digest[2].toInt() and 0xFF) shl 16) or
            ((digest[3].toInt() and 0xFF) shl 24)
        val bucket = ((rawInt.toLong() and 0xFFFFFFFFL) % dims.toLong()).toInt()
        val sign = if ((digest[4].toInt() and 1) == 0) 1f else -1f
        return bucket to sign
    }

    fun embedTextLocal(text: String, dims: Int = VECTOR_DIM): FloatArray {
        val clean = text.trim().lowercase()
        val vec = FloatArray(dims)
        if (clean.isEmpty()) return vec

        val tokens = tokenRegex.findAll(clean).map { it.value }.take(1500).toList()
        if (tokens.isEmpty()) return vec

        var prevNorm = ""
        for (raw in tokens) {
            val norm = normalizeToken(raw)
            val (b, s) = hashFeature("w:$norm", dims)
            vec[b] += s * 1.2f

            val concept = synonymToConcept[raw] ?: synonymToConcept[norm]
            if (concept != null) {
                val (cb, cs) = hashFeature("c:$concept", dims)
                vec[cb] += cs * 1.8f
            }

            if (prevNorm.isNotEmpty()) {
                val (bb, bs) = hashFeature("b:${prevNorm}_$norm", dims)
                vec[bb] += bs * 0.75f
            }
            prevNorm = norm

            if (raw.length >= 4) {
                val padded = "^$raw$"
                for (i in 0..(padded.length - 3)) {
                    val tri = padded.substring(i, i + 3)
                    val (tb, ts) = hashFeature("g:$tri", dims)
                    vec[tb] += ts * 0.35f
                }
            }
        }

        var normSq = 0.0
        for (v in vec) normSq += (v * v).toDouble()
        if (normSq <= 0.0) return vec
        val inv = (1.0 / sqrt(normSq)).toFloat()
        for (i in vec.indices) vec[i] *= inv
        return vec
    }

    fun packVector(vec: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in vec) buf.putFloat(v)
        return buf.array()
    }

    fun unpackVector(blob: ByteArray): FloatArray {
        if (blob.isEmpty() || blob.size % 4 != 0) return FloatArray(0)
        val buf = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(blob.size / 4)
        for (i in out.indices) out[i] = buf.getFloat()
        return out
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        for (i in a.indices) dot += (a[i] * b[i]).toDouble()
        return max(-1.0, min(1.0, dot))
    }

    fun reciprocalRankFusion(
        lexicalIds: List<Long>,
        semanticRanked: List<Pair<Long, Double>>,
        k: Int = 35
    ): Map<Long, FusionEntry> {
        val lexRanks = lexicalIds.mapIndexed { idx, id -> id to (idx + 1) }.toMap()
        val semRanks = semanticRanked.mapIndexed { idx, pair -> pair.first to (idx + 1) }.toMap()
        val semSims = semanticRanked.toMap()

        val allIds = (lexRanks.keys + semRanks.keys).toSet()
        return buildMap {
            for (id in allIds) {
                var score = 0.0
                val inLex = lexRanks.containsKey(id)
                val inSem = semRanks.containsKey(id)
                lexRanks[id]?.let { r -> score += 1.0 / (k + r) }
                semRanks[id]?.let { r -> score += 1.0 / (k + r) + max(0.0, semSims[id] ?: 0.0) * 0.015 }
                val mode = when {
                    inLex && inSem -> "hybrid"
                    inLex -> "lexical"
                    else -> "semantic"
                }
                put(
                    id,
                    FusionEntry(
                        rrfScore = (score * 100000.0).toLong() / 100000.0,
                        semanticScore = ((semSims[id] ?: 0.0) * 1000.0).toLong() / 1000.0,
                        matchMode = mode
                    )
                )
            }
        }
    }
}
