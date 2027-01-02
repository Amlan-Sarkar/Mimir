package com.mimir.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mimir.app.model.KnowledgeTask
import com.mimir.app.ui.MimirUiState
import com.mimir.app.ui.MimirViewModel
import com.mimir.app.ui.theme.MimirColors

@Composable
fun TasksScreen(state: MimirUiState, viewModel: MimirViewModel) {
    val context = LocalContext.current
    var newTitle by remember { mutableStateOf("") }
    var newDue by remember { mutableStateOf("") }
    var newPrio by remember { mutableStateOf("medium") }
    var editingTask by remember { mutableStateOf<KnowledgeTask?>(null) }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.height(2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("all" to "All", "pending" to "Pending", "done" to "Done").forEach { (k, lbl) ->
                FilterChip(selected = state.taskFilter == k, onClick = { viewModel.setTaskFilter(k) }, label = { Text(lbl, fontSize = 12.sp) })
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = newTitle, onValueChange = { newTitle = it }, placeholder = { Text("Add task...", fontSize = 13.sp) }, singleLine = true, modifier = Modifier.weight(1.4f))
            OutlinedTextField(value = newDue, onValueChange = { newDue = it }, placeholder = { Text("Due", fontSize = 13.sp) }, singleLine = true, modifier = Modifier.weight(0.8f))
            IconButton(onClick = {
                viewModel.addManualTask(newTitle, newDue, newPrio)
                newTitle = ""
                newDue = ""
            }) {
                Icon(Icons.Default.AddCircle, contentDescription = "Add Task", tint = MimirColors.Primary)
            }
        }

        if (state.duplicateGroups.isNotEmpty()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MimirColors.Amber.copy(alpha = 0.14f)),
                border = BorderStroke(1.dp, MimirColors.Amber.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${state.duplicateGroups.size} duplicate group(s) detected", color = MimirColors.Text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        viewModel.mergeAllDuplicateTasks { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
                    }) { Text("Merge All", color = MimirColors.Amber, fontWeight = FontWeight.Bold) }
                }
            }
        }

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.tasks.isEmpty()) {
                item { EmptyCard("No tasks yet. Speak a task in Capture or add one above.") }
            } else {
                items(state.tasks, key = { "task_${it.id}" }) { t ->
                    Card(colors = CardDefaults.cardColors(containerColor = MimirColors.Surface), border = BorderStroke(1.dp, MimirColors.Border), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = t.status == "done", onCheckedChange = { viewModel.toggleTaskDone(t.id, it) })
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(t.title, color = if (t.status == "done") MimirColors.Muted else MimirColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                                    val sub = listOfNotNull(t.dueLabel.takeIf { it.isNotBlank() }?.let { "Due: $it" }, t.itemTitle).joinToString(" · ")
                                    Text(sub, color = MimirColors.Muted, fontSize = 11.5.sp)
                                }
                                PriorityPill(t.priority)
                            }
                            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                TextButton(onClick = { editingTask = t }) { Text("Edit", fontSize = 11.sp) }
                                if (t.itemId != null) {
                                    TextButton(onClick = { viewModel.selectItem(t.itemId, "extracted", t.sourceQuote) }) { Text("Trace", color = MimirColors.Cyan, fontSize = 11.sp) }
                                }
                                TextButton(onClick = { viewModel.deleteTask(t.id) }) { Text("Delete", color = MimirColors.Danger, fontSize = 11.sp) }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(14.dp)) }
        }
    }

    editingTask?.let { cur ->
        var editTitle by remember(cur.id) { mutableStateOf(cur.title) }
        var editDue by remember(cur.id) { mutableStateOf(cur.dueLabel) }
        AlertDialog(
            onDismissRequest = { editingTask = null },
            title = { Text("Edit Task") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = editTitle, onValueChange = { editTitle = it }, label = { Text("Title") })
                    OutlinedTextField(value = editDue, onValueChange = { editDue = it }, label = { Text("Due label") })
                }
            },
            confirmButton = {
                Button(onClick = {
                    if (editTitle.isNotBlank()) viewModel.editTask(cur.id, editTitle.trim(), editDue.trim())
                    editingTask = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingTask = null }) { Text("Cancel") } }
        )
    }
}

@Composable
fun AskScreen(state: MimirUiState, viewModel: MimirViewModel) {
    var questionInput by remember { mutableStateOf("") }
    val prompts = listOf(
        "Give me all the decisions we made and show what is still pending.",
        "Identify any conflicting numbers or statements across my documents.",
        "What are my pending tasks and upcoming deadlines?"
    )

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.height(2.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Ask Your Knowledge", color = MimirColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (state.askHistory.isNotEmpty()) {
                TextButton(onClick = { viewModel.clearAskHistory() }) { Text("Clear", color = MimirColors.Muted, fontSize = 12.sp) }
            }
        }

        if (state.collections.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(selected = state.askScopeCollectionId == null, onClick = { viewModel.setAskScope(null) }, label = { Text("All Vault", fontSize = 11.sp) })
                }
                items(state.collections) { c ->
                    FilterChip(selected = state.askScopeCollectionId == c.id, onClick = { viewModel.setAskScope(c.id) }, label = { Text(c.name, fontSize = 11.sp) })
                }
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(prompts) { p ->
                AssistChip(onClick = { viewModel.askQuestion(p) }, label = { Text(p.take(36) + "…", fontSize = 11.sp) })
            }
        }

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.askHistory.isEmpty()) {
                item { EmptyCard("Ask anything across your voice sessions, documents, OCR screenshots, and tasks.") }
            } else {
                items(state.askHistory) { entry ->
                    Card(colors = CardDefaults.cardColors(containerColor = MimirColors.Primary.copy(alpha = 0.14f)), border = BorderStroke(1.dp, MimirColors.Primary.copy(alpha = 0.35f)), modifier = Modifier.fillMaxWidth()) {
                        Text(entry.question, color = MimirColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, modifier = Modifier.padding(12.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    Card(colors = CardDefaults.cardColors(containerColor = MimirColors.Surface), border = BorderStroke(1.dp, MimirColors.Border), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(entry.answer, color = MimirColors.Text, fontSize = 13.sp)
                            if (entry.citations.isNotEmpty()) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(entry.citations) { c ->
                                        AssistChip(
                                            onClick = { viewModel.selectItem(c.itemId) },
                                            label = { Text("📄 ${c.title} (${c.matchMode})", fontSize = 11.sp) }
                                        )
                                    }
                                }
                            }
                            Text("Engine: ${entry.providerUsed}", color = MimirColors.Muted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 10.dp)) {
            OutlinedTextField(
                value = questionInput,
                onValueChange = { questionInput = it },
                placeholder = { Text("Ask Mimir across your vault...", fontSize = 13.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val q = questionInput
                    questionInput = ""
                    viewModel.askQuestion(q)
                },
                enabled = !state.isBusy
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, null, modifier = Modifier.size(16.dp))
            }
        }
    }
}
