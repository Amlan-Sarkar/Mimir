package com.mimir.app.engine

import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.StringReader
import java.util.zip.ZipInputStream

object OfficeParsers {

    private val transcriptLineRegex = Regex("(?m)^[A-Za-z][A-Za-z0-9 _-]{1,24}:\\s+")

    fun looksLikeTranscript(text: String): Boolean =
        transcriptLineRegex.findAll(text).count() >= 3

    fun parseCsvBytes(bytes: ByteArray): String {
        val raw = bytes.toString(Charsets.UTF_8)
        val out = mutableListOf<String>()
        val lines = raw.lines()
        for ((idx, line) in lines.withIndex()) {
            if (idx >= 150) {
                out.add("... (truncated preview)")
                break
            }
            val cells = splitCsvLine(line).map { it.trim() }.filter { it.isNotEmpty() }
            if (cells.isNotEmpty()) out.add(cells.joinToString(" | "))
        }
        return out.joinToString("\n").ifBlank { raw.take(10000) }
    }

    private fun splitCsvLine(line: String): List<String> {
        val res = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        for (ch in line) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch == ',' && !inQuotes -> {
                    res.add(cur.toString())
                    cur.clear()
                }
                else -> cur.append(ch)
            }
        }
        res.add(cur.toString())
        return res
    }

    fun parseDocxBytes(bytes: ByteArray): String {
        val docXml = readZipEntryText(bytes, "word/document.xml") ?: return ""
        return extractXmlTagText(docXml, setOf("t"), spaceBetweenElements = false).take(24000)
    }

    fun parsePptxBytes(bytes: ByteArray): String {
        val slides = mutableListOf<Pair<Int, String>>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name
                if (name.startsWith("ppt/slides/slide") && name.endsWith(".xml")) {
                    val num = Regex("slide(\\d+)\\.xml").find(name)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 999
                    val xml = zis.readBytes().toString(Charsets.UTF_8)
                    val txt = extractXmlTagText(xml, setOf("t"), spaceBetweenElements = true)
                    if (txt.isNotBlank()) slides.add(num to txt)
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        slides.sortBy { it.first }
        return slides.joinToString("\n") { (idx, txt) -> "Slide $idx: $txt" }.take(24000)
            .ifBlank { "Presentation uploaded with no readable slide text." }
    }

    fun parseXlsxBytes(bytes: ByteArray): String {
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "xl/sharedStrings.xml" || (entry.name.startsWith("xl/worksheets/sheet") && entry.name.endsWith(".xml"))) {
                    entries[entry.name] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it.toString(Charsets.UTF_8)) } ?: emptyList()
        val sheetNames = entries.keys.filter { it.startsWith("xl/worksheets/sheet") }.sorted().take(5)
        val out = mutableListOf<String>()
        for (sname in sheetNames) {
            out.add("Sheet: ${sname.substringAfterLast('/')}")
            val xml = entries[sname]?.toString(Charsets.UTF_8) ?: continue
            parseWorksheetRows(xml, sharedStrings, out)
        }
        return out.joinToString("\n").take(24000).ifBlank { "Spreadsheet uploaded with no readable cell text." }
    }

    private fun readZipEntryText(bytes: ByteArray, targetName: String): String? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == targetName) return zis.readBytes().toString(Charsets.UTF_8)
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return null
    }

    private fun extractXmlTagText(xml: String, textTags: Set<String>, spaceBetweenElements: Boolean): String {
        return try {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))
            val sb = StringBuilder()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "p" && sb.isNotEmpty()) {
                    sb.append('\n')
                } else if (event == XmlPullParser.START_TAG && parser.name in textTags) {
                    val t = parser.nextText()
                    if (t.isNotBlank()) {
                        if (spaceBetweenElements && sb.isNotEmpty() && !sb.endsWith('\n')) sb.append(' ')
                        sb.append(t)
                    }
                }
                event = parser.next()
            }
            sb.toString().trim()
        } catch (_: Exception) {
            Regex("<[^>]+>").replace(xml, " ").replace(Regex("\\s+"), " ").trim()
        }
    }

    private fun parseSharedStrings(xml: String): List<String> {
        val list = mutableListOf<String>()
        try {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))
            var cur: StringBuilder? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        if (parser.name == "si") cur = StringBuilder()
                        else if (parser.name == "t" && cur != null) cur.append(parser.nextText())
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "si" && cur != null) {
                            list.add(cur.toString())
                            cur = null
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
        }
        return list
    }

    private fun parseWorksheetRows(xml: String, shared: List<String>, out: MutableList<String>) {
        try {
            val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))
            var rowCount = 0
            var rowVals: MutableList<String>? = null
            var cellType = ""
            var event = parser.eventType
            loop@ while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "row" -> {
                            if (rowCount++ > 120) break@loop
                            rowVals = mutableListOf()
                        }
                        "c" -> cellType = parser.getAttributeValue(null, "t") ?: ""
                        "v" -> if (rowVals != null) {
                            val raw = parser.nextText().trim()
                            val valText = if (cellType == "s") {
                                raw.toIntOrNull()?.let { idx -> shared.getOrNull(idx) } ?: raw
                            } else raw
                            if (valText.isNotEmpty()) rowVals.add(valText)
                        }
                        "t" -> if (rowVals != null) {
                            val txt = parser.nextText().trim()
                            if (txt.isNotEmpty()) rowVals.add(txt)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "row" && rowVals != null) {
                            if (rowVals.isNotEmpty()) out.add(rowVals.joinToString(" | "))
                            rowVals = null
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
        }
    }
}
