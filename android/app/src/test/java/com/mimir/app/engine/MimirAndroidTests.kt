package com.mimir.app.engine

import com.mimir.app.model.KnowledgeItem
import com.mimir.app.model.KnowledgeTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MimirAndroidTests {

    @Test
    fun offlineEngineExtractsTasksDeadlinesDecisionsAndPeople() {
        val sample = "I need to finish Droply's new interface by Sunday. " +
            "We decided to use SQLite FTS5 for offline speed. " +
            "First, fix the download queue. Ask Rahul to review the new design."

        val res = IntelligenceEngine.analyzeTextOffline(sample, inputKind = "voice")
        assertTrue(res.decisions.isNotEmpty())
        assertTrue("Rahul" in res.entities.people)
        assertTrue("Sunday" in res.entities.dates)
        assertTrue(res.tasks.any { "download queue" in it.title.lowercase() })
        assertTrue(res.tasks.any { "rahul" in it.title.lowercase() })
    }

    @Test
    fun semanticEngineAndHybridRankerSurfaceSynonymMatches() {
        val target = KnowledgeItem(
            id = 1L,
            title = "Electricity Statement August",
            inputKind = "document",
            detectedDomain = "Business Document",
            originalInput = "[PDF]",
            extractedText = "Monthly kwh energy statement receipt from grid operator for $84.50.",
            summary = "Electricity statement for $84.50"
        )
        val unrelated = KnowledgeItem(
            id = 2L,
            title = "Grocery List",
            inputKind = "text",
            originalInput = "Apples and milk",
            extractedText = "Buy apples, oats, and coffee beans.",
            summary = "Groceries"
        )

        val (ranked, fused) = IntelligenceEngine.rankForQuestion("power utility bill", listOf(unrelated, target))
        assertTrue(ranked.isNotEmpty())
        assertEquals(1L, ranked.first().id)
        assertTrue(fused.containsKey(1L))
    }

    @Test
    fun crossDocumentAskDetectsConflictingFigures() {
        val docA = KnowledgeItem(
            id = 10L,
            title = "Quote A",
            inputKind = "text",
            originalInput = "a",
            extractedText = "Cloud migration estimate is $4,500.",
            summary = "Quote A $4,500",
            structured = com.mimir.app.model.StructuredPayload(
                entities = com.mimir.app.model.ExtractedEntities(figures = listOf("$4,500"))
            )
        )
        val docB = KnowledgeItem(
            id = 11L,
            title = "Quote B",
            inputKind = "text",
            originalInput = "b",
            extractedText = "Updated cloud migration estimate is $9,200.",
            summary = "Quote B $9,200",
            structured = com.mimir.app.model.StructuredPayload(
                entities = com.mimir.app.model.ExtractedEntities(figures = listOf("$9,200"))
            )
        )
        val task = KnowledgeTask(id = 1L, itemId = 10L, itemTitle = "Quote A", title = "Confirm vendor quote", dueLabel = "Friday")

        val ans = IntelligenceEngine.askKnowledgeOffline("Any conflicting costs or pending tasks?", listOf(docA, docB), listOf(task))
        assertTrue("Different figures" in ans.answer)
        assertTrue("Confirm vendor quote" in ans.answer)
        assertEquals(2, ans.citations.size)
    }

    @Test
    fun officeParsersParseCsvAndPptxSlidesCleanly() {
        val csv = "Category,Cost\nCloud,$120\nDomain,$15\n".toByteArray()
        val parsedCsv = OfficeParsers.parseCsvBytes(csv)
        assertTrue("Cloud | $120" in parsedCsv)

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("ppt/slides/slide1.xml"))
            zos.write("<p:sld><a:t>Architecture Decision: Use local SQLite</a:t></p:sld>".toByteArray())
            zos.closeEntry()
        }
        val parsedPptx = OfficeParsers.parsePptxBytes(baos.toByteArray())
        assertTrue("Use local SQLite" in parsedPptx)
    }
}
