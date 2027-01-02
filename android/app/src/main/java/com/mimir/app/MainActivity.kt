package com.mimir.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.mimir.app.ui.MimirTab
import com.mimir.app.ui.MimirViewModel
import com.mimir.app.ui.components.SettingsDialog
import com.mimir.app.ui.screens.AskScreen
import com.mimir.app.ui.screens.CaptureScreen
import com.mimir.app.ui.screens.HomeScreen
import com.mimir.app.ui.screens.LibraryScreen
import com.mimir.app.ui.screens.TasksScreen
import com.mimir.app.ui.theme.MimirColors
import com.mimir.app.ui.theme.MimirTheme
import com.mimir.app.voice.AudioCaptureHelper

class MainActivity : ComponentActivity() {

    private val viewModel: MimirViewModel by viewModels()
    private lateinit var audioHelper: AudioCaptureHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioHelper = AudioCaptureHelper(this)
        handleIncomingShare(intent)

        setContent {
            MimirTheme {
                MimirAppScaffold(
                    viewModel = viewModel,
                    audioHelper = audioHelper,
                    hasMicPermission = {
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShare(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { audioHelper.stopSpeechDictation() }
        runCatching { audioHelper.stopAudioRecording() }
    }

    @Suppress("DEPRECATION")
    private fun handleIncomingShare(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val streamUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                }
                if (streamUri != null) {
                    viewModel.captureUris(listOf(streamUri), "auto", null) { msg ->
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
                    val sharedTitle = intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim()
                    if (sharedText.isNotEmpty()) {
                        val isUrl = sharedText.startsWith("http://") || sharedText.startsWith("https://")
                        viewModel.captureTextOrUrl(
                            title = sharedTitle,
                            text = if (isUrl) "" else sharedText,
                            url = if (isUrl) sharedText else "",
                            inputKind = if (isUrl) "link" else "text",
                            outputMode = "auto",
                            collectionId = null
                        ) { msg ->
                            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                if (!uris.isNullOrEmpty()) {
                    viewModel.captureUris(uris, "auto", null) { msg ->
                        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MimirAppScaffold(
    viewModel: MimirViewModel,
    audioHelper: AudioCaptureHelper,
    hasMicPermission: () -> Boolean
) {
    val state by viewModel.uiState.collectAsState()
    var showSettings by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current

    val micPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(context, "Microphone permission is needed for voice capture.", Toast.LENGTH_SHORT).show()
    }

    val filesPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.captureUris(uris, "auto", state.libraryCollectionId) { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    val vaultImportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            viewModel.importVaultFromUri(uri) { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(
        containerColor = MimirColors.Bg,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MimirColors.Surface),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Image(
                                painter = painterResource(id = R.drawable.mimir_logo),
                                contentDescription = "Mimir",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(34.dp).clip(RoundedCornerShape(9.dp))
                            )
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("Mimir", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MimirColors.Text)
                                Text("Understand everything", fontSize = 11.sp, color = MimirColors.Muted)
                            }
                        }
                    },
                    actions = {
                        if (state.isBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MimirColors.Cyan)
                            Spacer(Modifier.width(8.dp))
                        }
                        IconButton(onClick = { showSettings = true }) {
                            Icon(Icons.Default.Settings, contentDescription = "Settings", tint = MimirColors.Muted)
                        }
                    }
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(Brush.horizontalGradient(listOf(MimirColors.Cyan, MimirColors.Primary)))
                )
            }
        },
        bottomBar = {
            NavigationBar(containerColor = MimirColors.Surface) {
                NavigationBarItem(
                    selected = state.activeTab == MimirTab.HOME,
                    onClick = { viewModel.selectTab(MimirTab.HOME) },
                    icon = { Icon(Icons.Default.Home, null) },
                    label = { Text("Home", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = state.activeTab == MimirTab.CAPTURE,
                    onClick = { viewModel.selectTab(MimirTab.CAPTURE) },
                    icon = { Icon(Icons.Default.Mic, null) },
                    label = { Text("Capture", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = state.activeTab == MimirTab.LIBRARY,
                    onClick = { viewModel.selectTab(MimirTab.LIBRARY) },
                    icon = { Icon(Icons.AutoMirrored.Filled.LibraryBooks, null) },
                    label = { Text("Library", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = state.activeTab == MimirTab.TASKS,
                    onClick = { viewModel.selectTab(MimirTab.TASKS) },
                    icon = { Icon(Icons.Default.CheckCircle, null) },
                    label = { Text("Tasks", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = state.activeTab == MimirTab.ASK,
                    onClick = { viewModel.selectTab(MimirTab.ASK) },
                    icon = { Icon(Icons.Default.AutoAwesome, null) },
                    label = { Text("Ask AI", fontSize = 10.sp) }
                )
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (state.activeTab) {
                MimirTab.HOME -> HomeScreen(state, viewModel)
                MimirTab.CAPTURE -> CaptureScreen(
                    state = state,
                    viewModel = viewModel,
                    audioHelper = audioHelper,
                    hasMicPermission = hasMicPermission,
                    requestMicPermission = { micPermLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onPickFiles = {
                        filesPickerLauncher.launch(
                            arrayOf(
                                "application/pdf",
                                "text/*",
                                "image/*",
                                "audio/*",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                "*/*"
                            )
                        )
                    }
                )
                MimirTab.LIBRARY -> LibraryScreen(state, viewModel)
                MimirTab.TASKS -> TasksScreen(state, viewModel)
                MimirTab.ASK -> AskScreen(state, viewModel)
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            settings = state.settings,
            semanticVectorCount = state.semanticIndexCount,
            onDismiss = { showSettings = false },
            onSaveSettings = {
                viewModel.saveSettings(it)
                Toast.makeText(context, "Settings saved", Toast.LENGTH_SHORT).show()
            },
            onRebuildIndex = {
                viewModel.rebuildIndex { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
            },
            onExportVault = {
                runCatching { context.startActivity(Intent.createChooser(viewModel.createExportVaultIntent(), "Export Mimir Vault")) }
            },
            onImportVault = {
                vaultImportLauncher.launch(arrayOf("application/json", "*/*"))
            }
        )
    }
}
