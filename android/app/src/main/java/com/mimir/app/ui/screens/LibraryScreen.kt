package com.mimir.app.ui.screens

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mimir.app.model.KnowledgeItem
import com.mimir.app.ui.MimirUiState
import com.mimir.app.ui.MimirViewModel
import com.mimir.app.ui.theme.MimirColors

@Composable
fun LibraryScreen(state: MimirUiState, viewModel: MimirViewModel) {
    val context = LocalContext.current
    var showCreateColDialog by remember { mutableStateOf(false) }
    var newColName by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = state.libraryQuery,
                onValueChange = { viewModel.setLibrarySearch(it) },
                placeholder = { Text("Hybrid search (meaning + keywords)...", fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, null, tint = MimirColors.Cyan) },
                trailingIcon = {
                    if (state.libraryQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.setLibrarySearch("") }) { Icon(Icons.Default.Close, null) }
                    }
                },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { showCreateColDialog = true }) {
                Icon(Icons.Default.CreateNewFolder, contentDescription = "New Collection", tint = MimirColors.Primary)
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val kinds = listOf(
                "all" to "All",
                "voice" to "Voice",
                "audio" to "Audio",
                "document" to "Docs",
                "spreadsheet" to "Sheets",
                "image" to "Images",
                "link" to "Links"
            )
            items(kinds) { (k, lbl) ->
                FilterChip(
                    selected = !state.favoritesOnly && state.libraryKind == k,
                    onClick = { viewModel.setLibraryFilter(k, false) },
                    label = { Text(lbl, fontSize = 11.sp) }
                )
            }
            item {
                FilterChip(
                    selected = state.favoritesOnly,
                    onClick = { viewModel.setLibraryFilter("all", !state.favoritesOnly) },
                    label = { Text("★ Starred", fontSize = 11.sp) }
                )
            }
        }

        if (state.collections.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = state.libraryCollectionId == null,
                        onClick = { viewModel.setLibraryCollectionFilter(null) },
                        label = { Text("All Collections", fontSize = 11.sp) }
                    )
                }
                items(state.collections) { c ->
                    FilterChip(
                        selected = state.libraryCollectionId == c.id,
                        onClick = { viewModel.setLibraryCollectionFilter(if (state.libraryCollectionId == c.id) null else c.id) },
                        label = { Text("${c.name} (${c.itemCount})", fontSize = 11.sp) }
                    )
                }
            }
        }

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.libraryItems.isEmpty()) {
                item { EmptyCard("No knowledge items found for this filter.") }
            } else {
                items(state.libraryItems, key = { "lib_${it.id}" }) { item ->
                    val isSelected = state.selectedItem?.id == item.id
                    Card(
                        colors = CardDefaults.cardColors(containerColor = if (isSelected) MimirColors.SurfaceElevated else MimirColors.Surface),
                        border = BorderStroke(1.dp, if (isSelected) MimirColors.Primary else MimirColors.Border),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().clickable { viewModel.selectItem(item.id) }
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    (if (item.isFavorite) "★ " else "") + item.title,
                                    color = MimirColors.Text,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Surface(color = MimirColors.Primary.copy(alpha = 0.2f), shape = RoundedCornerShape(6.dp)) {
                                    Text(item.inputKind, color = MimirColors.Cyan, fontSize = 10.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            }
                            val meta = listOfNotNull(
                                item.detectedDomain,
                                "${item.tasks.size} action(s)",
                                item.matchMode
                            ).joinToString(" · ")
                            Text(meta, color = MimirColors.Muted, fontSize = 11.sp)
                            Text(item.summary, color = MimirColors.Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }

            state.selectedItem?.let { sel ->
                item {
                    HorizontalDivider(color = MimirColors.Border, modifier = Modifier.padding(vertical = 4.dp))
                    ItemInspectorCard(item = sel, state = state, viewModel = viewModel) { intent ->
                        runCatching { context.startActivity(Intent.createChooser(intent, "Share Mimir Note")) }
                    }
                }
            }
            item { Spacer(Modifier.height(14.dp)) }
        }
    }

    if (showCreateColDialog) {
        AlertDialog(
            onDismissRequest = { showCreateColDialog = false },
            title = { Text("New Collection") },
            text = {
                OutlinedTextField(value = newColName, onValueChange = { newColName = it }, placeholder = { Text("e.g., Work, Research, Bills") }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = {
                    if (newColName.isNotBlank()) viewModel.createCollection(newColName)
                    newColName = ""
                    showCreateColDialog = false
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateColDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ItemInspectorCard(
    item: KnowledgeItem,
    state: MimirUiState,
    viewModel: MimirViewModel,
    onShareIntent: (Intent) -> Unit
) {
    val context = LocalContext.current
    var editableNotes by remember(item.id) { mutableStateOf(item.userNotes) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MimirColors.Surface),
        border = BorderStroke(1.dp, MimirColors.Border),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(item.title, color = MimirColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("${item.detectedDomain} · ${item.sourceRef} · ${item.providerUsed}", color = MimirColors.Muted, fontSize = 11.sp)
                }
                Row {
                    IconButton(onClick = { viewModel.toggleFavorite(item.id, !item.isFavorite) }) {
                        Icon(if (item.isFavorite) Icons.Default.Star else Icons.Default.StarBorder, null, tint = MimirColors.Amber)
                    }
                    IconButton(onClick = { onShareIntent(viewModel.createMarkdownExportIntent(item)) }) {
                        Icon(Icons.Default.Share, null, tint = MimirColors.Cyan)
                    }
                    IconButton(onClick = { viewModel.deleteItem(item.id) }) {
                        Icon(Icons.Default.Delete, null, tint = MimirColors.Danger)
                    }
                }
            }

            if (state.collections.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(selected = item.collectionId == null, onClick = { viewModel.assignItemCollection(item.id, null) }, label = { Text("No Folder", fontSize = 11.sp) })
                    }
                    items(state.collections) { c ->
                        FilterChip(selected = item.collectionId == c.id, onClick = { viewModel.assignItemCollection(item.id, c.id) }, label = { Text(c.name, fontSize = 11.sp) })
                    }
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val tabs = listOf(
                    "structured" to "Structured",
                    "tasks" to "Actions (${item.tasks.size})",
                    "extracted" to "Extracted",
                    "original" to "Original"
                )
                items(tabs) { (k, label) ->
                    FilterChip(selected = state.detailTab == k, onClick = { viewModel.setDetailTab(k) }, label = { Text(label, fontSize = 11.sp) })
                }
            }

            when (state.detailTab) {
                "structured" -> {
                    Text(item.summary, color = MimirColors.Text, fontSize = 13.sp)
                    if (item.structured.highlights.isNotEmpty()) {
                        Text("Key Highlights", color = MimirColors.Cyan, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        item.structured.highlights.forEach { Text("• $it", color = MimirColors.Muted, fontSize = 12.5.sp) }
                    }
                    if (item.structured.decisions.isNotEmpty()) {
                        Text("Decisions", color = MimirColors.Emerald, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        item.structured.decisions.forEach { Text("• $it", color = MimirColors.Text, fontSize = 12.5.sp) }
                    }
                    if (item.structured.questions.isNotEmpty()) {
                        Text("Open Questions", color = MimirColors.Amber, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        item.structured.questions.forEach { Text("• $it", color = MimirColors.Muted, fontSize = 12.5.sp) }
                    }
                    OutlinedTextField(
                        value = editableNotes,
                        onValueChange = { editableNotes = it },
                        label = { Text("Your Editable Notes", fontSize = 12.sp) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { viewModel.saveUserNotes(item.id, editableNotes) { Toast.makeText(context, "Notes saved", Toast.LENGTH_SHORT).show() } },
                        modifier = Modifier.align(Alignment.End)
                    ) { Text("Save Notes", fontSize = 12.sp) }
                }
                "tasks" -> {
                    if (item.tasks.isEmpty()) Text("No actions extracted from this item.", color = MimirColors.Muted, fontSize = 12.5.sp)
                    item.tasks.forEach { t ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(checked = t.status == "done", onCheckedChange = { viewModel.toggleTaskDone(t.id, it) })
                            Column(modifier = Modifier.weight(1f)) {
                                Text(t.title, color = MimirColors.Text, fontSize = 13.sp)
                                if (t.dueLabel.isNotBlank() || t.sourceQuote.isNotBlank()) {
                                    Text("${t.dueLabel} ${t.sourceQuote}".trim(), color = MimirColors.Muted, fontSize = 11.sp, maxLines = 2)
                                }
                            }
                            PriorityPill(t.priority)
                        }
                    }
                }
                "extracted" -> {
                    val q = state.highlightQuote.trim().take(120)
                    val idx = if (q.isNotEmpty()) item.extractedText.indexOf(q, ignoreCase = true) else -1
                    if (idx >= 0) {
                        val annotated = buildAnnotatedString {
                            append(item.extractedText.substring(0, idx))
                            withStyle(SpanStyle(background = MimirColors.Amber.copy(alpha = 0.35f), color = Color.White, fontWeight = FontWeight.Bold)) {
                                append(item.extractedText.substring(idx, idx + q.length))
                            }
                            append(item.extractedText.substring(idx + q.length))
                        }
                        Text(annotated, color = MimirColors.Text, fontSize = 12.5.sp)
                    } else {
                        Text(item.extractedText, color = MimirColors.Text, fontSize = 12.5.sp)
                    }
                }
                else -> {
                    Text(item.originalInput, color = MimirColors.Muted, fontSize = 12.sp)
                }
            }

            if (state.relatedItems.isNotEmpty()) {
                HorizontalDivider(color = MimirColors.Border)
                Text("Connected Knowledge", color = MimirColors.Primary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                state.relatedItems.forEach { rel ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MimirColors.SurfaceElevated),
                        modifier = Modifier.fillMaxWidth().clickable { viewModel.selectItem(rel.id) }
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(rel.title, color = MimirColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(rel.reason, color = MimirColors.Muted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
