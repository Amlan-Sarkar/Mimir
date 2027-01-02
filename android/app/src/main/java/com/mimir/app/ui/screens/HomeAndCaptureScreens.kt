package com.mimir.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mimir.app.ui.MimirTab
import com.mimir.app.ui.MimirUiState
import com.mimir.app.ui.MimirViewModel
import com.mimir.app.ui.theme.MimirColors
import com.mimir.app.voice.AudioCaptureHelper

@Composable
fun HomeScreen(state: MimirUiState, viewModel: MimirViewModel) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Knowledge", state.stats.totalItems.toString(), MimirColors.Cyan, Modifier.weight(1f))
                StatTile("Voice & Audio", state.stats.voiceSessions.toString(), MimirColors.Primary, Modifier.weight(1f))
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Pending Tasks", state.stats.pendingTasks.toString(), MimirColors.Amber, Modifier.weight(1f))
                StatTile("Decisions", state.stats.decisionsTracked.toString(), MimirColors.Emerald, Modifier.weight(1f))
            }
        }

        item {
            SectionHeader("Pending Actions", "View All") { viewModel.selectTab(MimirTab.TASKS) }
        }
        if (state.homePendingTasks.isEmpty()) {
            item {
                EmptyCard("No pending actions yet. Dictate a voice session or upload a file in Capture.")
            }
        } else {
            items(state.homePendingTasks, key = { "hp_${it.id}" }) { task ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MimirColors.Surface),
                    border = BorderStroke(1.dp, MimirColors.Border),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { task.itemId?.let { viewModel.selectItem(it, "extracted", task.sourceQuote) } }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = task.status == "done",
                            onCheckedChange = { viewModel.toggleTaskDone(task.id, it) }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(task.title, color = MimirColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            val meta = listOfNotNull(
                                task.itemTitle.takeIf { it.isNotBlank() },
                                task.dueLabel.takeIf { it.isNotBlank() }?.let { "Due: $it" }
                            ).joinToString(" · ")
                            if (meta.isNotBlank()) Text(meta, color = MimirColors.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        PriorityPill(task.priority)
                    }
                }
            }
        }

        item {
            SectionHeader("Recent Knowledge", "Library") { viewModel.selectTab(MimirTab.LIBRARY) }
        }
        if (state.recentItems.isEmpty()) {
            item { EmptyCard("Nothing saved yet. Tap Capture to start!") }
        } else {
            items(state.recentItems, key = { "ri_${it.id}" }) { item ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MimirColors.Surface),
                    border = BorderStroke(1.dp, MimirColors.Border),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.selectItem(item.id) }
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(item.title, color = MimirColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Surface(color = MimirColors.SurfaceElevated, shape = RoundedCornerShape(6.dp)) {
                                Text(item.detectedDomain, color = MimirColors.Cyan, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                        Text(item.summary, color = MimirColors.Muted, fontSize = 12.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
fun CaptureScreen(
    state: MimirUiState,
    viewModel: MimirViewModel,
    audioHelper: AudioCaptureHelper,
    hasMicPermission: () -> Boolean,
    requestMicPermission: () -> Unit,
    onPickFiles: () -> Unit
) {
    val context = LocalContext.current
    var voiceTitle by remember { mutableStateOf("") }
    var voiceTranscript by remember { mutableStateOf("") }
    var isDictating by remember { mutableStateOf(false) }
    var isRecordingAudio by remember { mutableStateOf(false) }

    var captureTitle by remember { mutableStateOf("") }
    var captureUrl by remember { mutableStateOf("") }
    var captureText by remember { mutableStateOf("") }
    var outputMode by remember { mutableStateOf("auto") }
    var selectedCollectionId by remember { mutableStateOf<Long?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // 1. Live Voice & Audio Capture Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MimirColors.Surface),
                border = BorderStroke(1.dp, MimirColors.Border),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Live Microphone Intelligence", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MimirColors.Text)
                            Text("Speak naturally or record audio for structured tasks, decisions & entities.", fontSize = 12.sp, color = MimirColors.Muted)
                        }
                        if (isDictating || isRecordingAudio) {
                            Surface(color = MimirColors.Danger.copy(alpha = 0.2f), shape = RoundedCornerShape(99.dp)) {
                                Text(if (isRecordingAudio) "● REC" else "● LIVE", color = MimirColors.Danger, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = {
                                if (!hasMicPermission()) {
                                    requestMicPermission()
                                    return@Button
                                }
                                if (isDictating) {
                                    audioHelper.stopSpeechDictation()
                                    isDictating = false
                                } else {
                                    val base = voiceTranscript.trim()
                                    val ok = audioHelper.startSpeechDictation(
                                        onPartialOrFinal = { chunk, isFinal ->
                                            val merged = if (base.isBlank()) chunk else "$base $chunk"
                                            voiceTranscript = merged
                                            viewModel.updateLivePreview(merged)
                                            if (isFinal) isDictating = false
                                        },
                                        onError = { err ->
                                            isDictating = false
                                            Toast.makeText(context, err, Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                    if (ok) isDictating = true else Toast.makeText(context, "Speech service unavailable — use Record Audio.", Toast.LENGTH_SHORT).show()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = if (isDictating) MimirColors.Danger else MimirColors.Primary),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(if (isDictating) Icons.Default.Stop else Icons.Default.Mic, null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isDictating) "Stop Mic" else "Dictate", fontSize = 13.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                if (!hasMicPermission()) {
                                    requestMicPermission()
                                    return@OutlinedButton
                                }
                                if (isRecordingAudio) {
                                    isRecordingAudio = false
                                    val file = audioHelper.stopAudioRecording()
                                    if (file != null) {
                                        viewModel.captureRecordedAudio(file, voiceTitle, outputMode, selectedCollectionId) { msg ->
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                } else {
                                    runCatching {
                                        audioHelper.startAudioRecording()
                                        isRecordingAudio = true
                                    }.onFailure {
                                        Toast.makeText(context, "Audio recorder error: ${it.message}", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            border = BorderStroke(1.dp, if (isRecordingAudio) MimirColors.Danger else MimirColors.Cyan.copy(alpha = 0.6f)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.GraphicEq, null, tint = if (isRecordingAudio) MimirColors.Danger else MimirColors.Cyan, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isRecordingAudio) "Save Audio" else "Record .m4a", fontSize = 13.sp, color = MimirColors.Text)
                        }
                    }

                    OutlinedTextField(
                        value = voiceTitle,
                        onValueChange = { voiceTitle = it },
                        label = { Text("Session Title (optional)", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = voiceTranscript,
                        onValueChange = {
                            voiceTranscript = it
                            viewModel.updateLivePreview(it)
                        },
                        label = { Text("Transcript / Spoken Notes", fontSize = 12.sp) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (state.livePreview.tasks.isNotEmpty() || state.livePreview.entities.people.isNotEmpty() || state.livePreview.entities.dates.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(state.livePreview.tasks) { t ->
                                AssistChip(onClick = {}, label = { Text("✓ ${t.title}", fontSize = 11.sp, maxLines = 1) })
                            }
                            items(state.livePreview.entities.people) { p ->
                                AssistChip(onClick = {}, label = { Text("👤 $p", fontSize = 11.sp) })
                            }
                            items(state.livePreview.entities.dates) { d ->
                                AssistChip(onClick = {}, label = { Text("📅 $d", fontSize = 11.sp) })
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val sample = "I need to finish Droply's new interface by Sunday. First, fix the download queue. Then test Android compatibility. Ask Rahul to review."
                            voiceTranscript = sample
                            viewModel.updateLivePreview(sample)
                        }) { Text("Load Sample", fontSize = 12.sp) }

                        Button(
                            onClick = {
                                viewModel.captureTextOrUrl(voiceTitle, voiceTranscript, "", "voice", outputMode, selectedCollectionId) { msg ->
                                    voiceTranscript = ""
                                    voiceTitle = ""
                                    viewModel.updateLivePreview("")
                                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                }
                            },
                            enabled = !state.isBusy,
                            colors = ButtonDefaults.buttonColors(containerColor = MimirColors.Emerald),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Analyze & Save Session", fontSize = 13.sp, color = Color.White, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 2. Universal Upload, Text & Web URL Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MimirColors.Surface),
                border = BorderStroke(1.dp, MimirColors.Border),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Files, Images (OCR), Audio & Links", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MimirColors.Text)
                    Text("Import PDF, DOCX, PPTX, XLSX, CSV, TXT/MD, Screenshots, or Audio (.mp3/.wav/.m4a).", fontSize = 12.sp, color = MimirColors.Muted)

                    Button(
                        onClick = onPickFiles,
                        enabled = !state.isBusy,
                        contentPadding = PaddingValues(0.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(46.dp)
                    ) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(MimirColors.Cyan, MimirColors.Primary))),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.UploadFile, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(if (state.isBusy) "Processing..." else "Select Files / Photos / Audio", color = Color.White, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    if (state.collections.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                FilterChip(selected = selectedCollectionId == null, onClick = { selectedCollectionId = null }, label = { Text("No Collection", fontSize = 11.sp) })
                            }
                            items(state.collections) { c ->
                                FilterChip(selected = selectedCollectionId == c.id, onClick = { selectedCollectionId = c.id }, label = { Text(c.name, fontSize = 11.sp) })
                            }
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val modes = listOf("auto" to "Auto", "quick_summary" to "Quick", "tasks_deadlines" to "Tasks", "study_flashcards" to "Flashcards")
                        items(modes) { (k, label) ->
                            FilterChip(selected = outputMode == k, onClick = { outputMode = k }, label = { Text(label, fontSize = 11.sp) })
                        }
                    }

                    OutlinedTextField(value = captureTitle, onValueChange = { captureTitle = it }, label = { Text("Title (optional)", fontSize = 12.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = captureUrl, onValueChange = { captureUrl = it }, label = { Text("https://... (optional web link)", fontSize = 12.sp) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = captureText, onValueChange = { captureText = it }, label = { Text("Or paste notes, emails, transcripts...", fontSize = 12.sp) }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())

                    Button(
                        onClick = {
                            viewModel.captureTextOrUrl(captureTitle, captureText, captureUrl, "text", outputMode, selectedCollectionId) { msg ->
                                captureTitle = ""
                                captureText = ""
                                captureUrl = ""
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = !state.isBusy,
                        colors = ButtonDefaults.buttonColors(containerColor = MimirColors.Primary),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Understand & Save", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun StatTile(label: String, value: String, accent: Color, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MimirColors.Surface),
        border = BorderStroke(1.dp, MimirColors.Border),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(label, fontSize = 12.sp, color = MimirColors.Muted)
            Spacer(Modifier.height(4.dp))
            Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = accent)
        }
    }
}

@Composable
fun SectionHeader(title: String, actionLabel: String, onAction: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = MimirColors.Text)
        TextButton(onClick = onAction) { Text(actionLabel, color = MimirColors.Cyan, fontSize = 12.sp) }
    }
}

@Composable
fun EmptyCard(text: String) {
    Card(colors = CardDefaults.cardColors(containerColor = MimirColors.Surface), border = BorderStroke(1.dp, MimirColors.Border), modifier = Modifier.fillMaxWidth()) {
        Text(text, color = MimirColors.Muted, fontSize = 13.sp, modifier = Modifier.padding(16.dp))
    }
}

@Composable
fun PriorityPill(priority: String) {
    val color = when (priority.lowercase()) {
        "high" -> MimirColors.Danger
        "low" -> MimirColors.Muted
        else -> MimirColors.Amber
    }
    Surface(color = color.copy(alpha = 0.16f), shape = RoundedCornerShape(6.dp)) {
        Text(priority.uppercase(), color = color, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
    }
}
