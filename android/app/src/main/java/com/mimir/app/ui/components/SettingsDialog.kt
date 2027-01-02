package com.mimir.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mimir.app.BuildConfig
import com.mimir.app.model.MimirSettings
import com.mimir.app.ui.theme.MimirColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDialog(
    settings: MimirSettings,
    semanticVectorCount: Int,
    onDismiss: () -> Unit,
    onSaveSettings: (MimirSettings) -> Unit,
    onRebuildIndex: () -> Unit,
    onExportVault: () -> Unit,
    onImportVault: () -> Unit
) {
    var provider by remember(settings) { mutableStateOf(settings.aiProvider) }
    var model by remember(settings) { mutableStateOf(settings.modelName) }
    var apiKey by remember(settings) { mutableStateOf(settings.apiKey) }
    var ollamaUrl by remember(settings) { mutableStateOf(settings.ollamaUrl) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MimirColors.Surface,
        contentColor = MimirColors.Text
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("AI Engine & Local Vault", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MimirColors.Text)
            Text("Mimir Mobile v${BuildConfig.VERSION_NAME} · ${semanticVectorCount} semantic vectors indexed", fontSize = 12.sp, color = MimirColors.Cyan)

            Text("Understanding Provider", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MimirColors.Muted)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("offline" to "Offline", "gemini" to "Gemini", "openai" to "OpenAI", "ollama" to "Ollama").forEach { (k, lbl) ->
                    FilterChip(selected = provider == k, onClick = { provider = k }, label = { Text(lbl, fontSize = 11.sp) })
                }
            }

            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("Model Override (optional)", fontSize = 12.sp) },
                placeholder = { Text("gemini-2.5-flash, gpt-4o-mini, llama3.2") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("API Key (stored locally on device)", fontSize = 12.sp) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = ollamaUrl,
                onValueChange = { ollamaUrl = it },
                label = { Text("Ollama URL (LAN / Tailscale)", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            HorizontalDivider(color = MimirColors.Border)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onExportVault,
                    border = BorderStroke(1.dp, MimirColors.Border),
                    modifier = Modifier.weight(1f)
                ) { Text("Export Vault", fontSize = 12.sp, color = MimirColors.Text) }

                OutlinedButton(
                    onClick = onImportVault,
                    border = BorderStroke(1.dp, MimirColors.Border),
                    modifier = Modifier.weight(1f)
                ) { Text("Import Vault", fontSize = 12.sp, color = MimirColors.Text) }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onRebuildIndex,
                    border = BorderStroke(1.dp, MimirColors.Cyan.copy(alpha = 0.5f)),
                    modifier = Modifier.weight(1f)
                ) { Text("Rebuild Vectors", fontSize = 12.sp, color = MimirColors.Cyan) }

                Button(
                    onClick = {
                        onSaveSettings(settings.copy(aiProvider = provider, modelName = model.trim(), apiKey = apiKey.trim(), ollamaUrl = ollamaUrl.trim()))
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("Save Settings", fontSize = 12.sp) }
            }

            Spacer(Modifier.height(18.dp))
        }
    }
}
