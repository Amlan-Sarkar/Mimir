package com.mimir.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

data class IngestedMobileContent(
    val suggestedTitle: String,
    val inputKind: String,
    val originalInput: String,
    val extractedText: String,
    val sourceRef: String,
    val imageBase64: String? = null,
    val imageMime: String? = null,
    val audioBase64: String? = null,
    val audioMime: String? = null,
    val processingEngine: String? = null
)

object FileIngestor {

    private var pdfBoxInitialized = false
    private val audioExts = listOf(".mp3", ".wav", ".m4a", ".aac", ".ogg", ".opus", ".flac", ".3gp", ".webm")

    private fun ensurePdfBox(context: Context) {
        if (!pdfBoxInitialized) {
            runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
            pdfBoxInitialized = true
        }
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx) ?: "shared_file"
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "shared_file"
    }

    suspend fun ingestUri(context: Context, uri: Uri): IngestedMobileContent = withContext(Dispatchers.IO) {
        val filename = resolveDisplayName(context, uri)
        val mime = context.contentResolver.getType(uri) ?: ""
        val lower = filename.lowercase()
        val stem = filename.substringBeforeLast('.').replace('_', ' ').replace('-', ' ').trim().ifEmpty { "Uploaded Item" }

        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("Unable to read selected file.")

        when {
            lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".json") || lower.endsWith(".log") -> {
                val txt = bytes.toString(Charsets.UTF_8).trim().take(24000)
                val kind = if (OfficeParsers.looksLikeTranscript(txt)) "conversation" else "document"
                IngestedMobileContent(stem, kind, txt, txt, filename)
            }
            lower.endsWith(".csv") -> {
                val txt = OfficeParsers.parseCsvBytes(bytes)
                IngestedMobileContent(stem, "spreadsheet", txt, txt, filename)
            }
            lower.endsWith(".xlsx") -> {
                val txt = OfficeParsers.parseXlsxBytes(bytes)
                IngestedMobileContent(stem, "spreadsheet", "[XLSX file: $filename]", txt, filename)
            }
            lower.endsWith(".docx") -> {
                val txt = OfficeParsers.parseDocxBytes(bytes)
                IngestedMobileContent(stem, "document", "[DOCX file: $filename]", txt, filename)
            }
            lower.endsWith(".pptx") -> {
                val txt = OfficeParsers.parsePptxBytes(bytes)
                IngestedMobileContent(stem, "document", "[PPTX file: $filename]", txt, filename)
            }
            lower.endsWith(".pdf") || mime == "application/pdf" -> {
                val (txt, engine) = extractPdfTextOrOcr(context, uri, bytes, filename)
                IngestedMobileContent(stem, "document", "[PDF file: $filename]", txt, filename, processingEngine = engine)
            }
            lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".bmp") || mime.startsWith("image/") -> {
                ingestImageBytes(stem, filename, bytes, mime)
            }
            audioExts.any { lower.endsWith(it) } || mime.startsWith("audio/") -> {
                val aMime = mime.ifBlank { inferAudioMime(lower) }
                val b64 = if (bytes.size <= 12 * 1024 * 1024) Base64.encodeToString(bytes, Base64.NO_WRAP) else null
                val fallback = "Audio file $filename uploaded. Configure Gemini or OpenAI BYOK in Settings for audio transcription, or use Live Mic for instant on-device dictation."
                IngestedMobileContent(
                    suggestedTitle = stem,
                    inputKind = "audio",
                    originalInput = "[Audio file: $filename ($aMime)]",
                    extractedText = fallback,
                    sourceRef = filename,
                    audioBase64 = b64,
                    audioMime = aMime
                )
            }
            else -> {
                val txt = bytes.toString(Charsets.UTF_8).trim().take(15000)
                IngestedMobileContent(stem, "document", txt, txt, filename)
            }
        }
    }

    suspend fun ingestRecordedAudioFile(file: File, titleHint: String): IngestedMobileContent = withContext(Dispatchers.IO) {
        val bytes = file.readBytes()
        val b64 = if (bytes.size <= 12 * 1024 * 1024) Base64.encodeToString(bytes, Base64.NO_WRAP) else null
        IngestedMobileContent(
            suggestedTitle = titleHint.ifBlank { "Recorded Voice Note" },
            inputKind = "audio",
            originalInput = "[Audio recording: ${file.name}]",
            extractedText = "Audio recording ${file.name} (${bytes.size / 1024} KB) saved. Configure Gemini or OpenAI in Settings for cloud speech transcription, or use Live Dictation for instant offline text.",
            sourceRef = file.name,
            audioBase64 = b64,
            audioMime = "audio/mp4"
        )
    }

    private suspend fun ingestImageBytes(stem: String, filename: String, bytes: ByteArray, rawMime: String): IngestedMobileContent {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val mime = rawMime.ifBlank { if (filename.lowercase().endsWith(".png")) "image/png" else "image/jpeg" }
        val scaledBytes = compressForCloud(bmp, bytes)
        val b64 = Base64.encodeToString(scaledBytes, Base64.NO_WRAP)
        val ocrText = if (bmp != null) runMlKitOcr(bmp) else ""
        val dims = if (bmp != null) "${bmp.width}x${bmp.height}" else "image"
        bmp?.recycle()

        val summaryLine = "Image $filename ($dims) uploaded."
        val combined = if (ocrText.isNotBlank()) "$ocrText\n\n[$summaryLine OCR: mlkit-latin+devanagari]" else "$summaryLine No readable text detected offline."
        return IngestedMobileContent(
            suggestedTitle = stem,
            inputKind = "image",
            originalInput = "[Image: $filename]",
            extractedText = combined,
            sourceRef = filename,
            imageBase64 = b64,
            imageMime = if (scaledBytes !== bytes) "image/jpeg" else mime,
            processingEngine = if (ocrText.isNotBlank()) "mlkit-ocr" else null
        )
    }

    private suspend fun extractPdfTextOrOcr(context: Context, uri: Uri, bytes: ByteArray, filename: String): Pair<String, String?> {
        ensurePdfBox(context)
        val directText = runCatching {
            PDDocument.load(bytes).use { doc ->
                val stripper = PDFTextStripper().apply {
                    startPage = 1
                    endPage = minOf(25, doc.numberOfPages)
                }
                stripper.getText(doc).trim()
            }
        }.getOrDefault("")
        if (directText.length >= 40) return directText.take(24000) to "pdfbox"

        // Fallback: render scanned PDF pages via PdfRenderer + ML Kit OCR
        val tmpPdf = File.createTempFile("mimir_pdf_", ".pdf", context.cacheDir)
        return try {
            FileOutputStream(tmpPdf).use { it.write(bytes) }
            val pfd = ParcelFileDescriptor.open(tmpPdf, ParcelFileDescriptor.MODE_READ_ONLY)
            val ocrPages = mutableListOf<String>()
            pfd.use { fd ->
                PdfRenderer(fd).use { renderer ->
                    val maxPages = minOf(6, renderer.pageCount)
                    for (idx in 0 until maxPages) {
                        renderer.openPage(idx).use { page ->
                            val scale = 2
                            val bmp = Bitmap.createBitmap(page.width * scale, page.height * scale, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val txt = runMlKitOcr(bmp)
                            bmp.recycle()
                            if (txt.isNotBlank()) ocrPages.add("[Page ${idx + 1} OCR]\n$txt")
                        }
                    }
                }
            }
            if (ocrPages.isNotEmpty()) ocrPages.joinToString("\n\n").take(24000) to "pdf-ocr"
            else "Uploaded PDF ($filename). No selectable text detected." to null
        } catch (_: Exception) {
            "Uploaded PDF ($filename)." to null
        } finally {
            runCatching { tmpPdf.delete() }
        }
    }

    private suspend fun runMlKitOcr(bitmap: Bitmap): String {
        val image = InputImage.fromBitmap(bitmap, 0)
        val latin = runCatching { recognizeWithClient(TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS), image) }.getOrDefault("")
        if (latin.length >= 16) return latin
        val deva = runCatching { recognizeWithClient(TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build()), image) }.getOrDefault("")
        return listOf(latin, deva).filter { it.isNotBlank() }.distinct().joinToString("\n").trim()
    }

    private suspend fun recognizeWithClient(client: com.google.mlkit.vision.text.TextRecognizer, image: InputImage): String =
        suspendCancellableCoroutine { cont ->
            client.process(image)
                .addOnSuccessListener { res ->
                    client.close()
                    if (cont.isActive) cont.resume(res.text.trim())
                }
                .addOnFailureListener {
                    client.close()
                    if (cont.isActive) cont.resume("")
                }
        }

    suspend fun fetchUrlContent(rawUrl: String): IngestedMobileContent = withContext(Dispatchers.IO) {
        var cleanUrl = rawUrl.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            cleanUrl = "https://$cleanUrl"
        }
        val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "MimirMobile/1.1")
        }
        val html = try {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1)
            ?.replace(Regex("\\s+"), " ")?.trim()?.take(120) ?: cleanUrl

        val stripped = html
            .replace(Regex("<(script|style|noscript|svg)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("</(p|div|li|h[1-6]|tr|br)>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .lines().map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.length > 2 }.joinToString("\n").take(24000)

        IngestedMobileContent(
            suggestedTitle = title,
            inputKind = "link",
            originalInput = cleanUrl,
            extractedText = stripped.ifBlank { "Saved link: $cleanUrl" },
            sourceRef = cleanUrl
        )
    }

    private fun compressForCloud(bmp: Bitmap?, originalBytes: ByteArray): ByteArray {
        if (bmp == null || originalBytes.size <= 1_800_000) return originalBytes
        val stream = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, stream)
        return stream.toByteArray()
    }

    private fun inferAudioMime(lower: String): String = when {
        lower.endsWith(".mp3") -> "audio/mpeg"
        lower.endsWith(".wav") -> "audio/wav"
        lower.endsWith(".m4a") || lower.endsWith(".aac") -> "audio/mp4"
        lower.endsWith(".ogg") || lower.endsWith(".opus") -> "audio/ogg"
        lower.endsWith(".flac") -> "audio/flac"
        else -> "audio/mp4"
    }
}
