package com.example.ui.screens

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import com.example.core.multimodal.DocumentMediaLoader
import java.io.File
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.language.BanglishTransliterator
import com.example.core.language.LanguageDetector
import com.example.core.language.LanguageRegistry
import com.example.core.multimodal.VoiceUiState
import com.example.ime.StudioSmartReplyCard
import com.example.ui.AiLabState
import com.example.ui.ImageGenUiState
import com.example.ui.LipiStudioViewModel
import com.example.ui.components.UniversalVoiceHomeDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiMultimodalLabScreen(
    viewModel: LipiStudioViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val aiState by viewModel.aiLabState.collectAsStateWithLifecycle()
    val intentVerify by viewModel.intentVerifyState.collectAsStateWithLifecycle()
    val isIntentVerifying by viewModel.isIntentVerifying.collectAsStateWithLifecycle()
    val multimodalState by viewModel.multimodalOutput.collectAsStateWithLifecycle()
    val selectedBitmap by viewModel.selectedImage.collectAsStateWithLifecycle()
    val docSummary by viewModel.loadedDocSummary.collectAsStateWithLifecycle()
    val imageGenState by viewModel.imageGenState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val openAiLabTrigger by viewModel.openAiLabTrigger.collectAsStateWithLifecycle()

    var sectionIndex by remember { mutableIntStateOf(0) }
    val sections = listOf("Smart Reply & Writer", "Translate & 200+", "Vision OCR & PDF", "Stickers & Voice")

    LaunchedEffect(openAiLabTrigger) {
        if (openAiLabTrigger > 0) {
            sectionIndex = 0
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("AI & Multimodal Lab", style = MaterialTheme.typography.headlineSmall)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            sections.forEachIndexed { idx, label ->
                FilterChip(
                    selected = sectionIndex == idx,
                    onClick = { sectionIndex = idx },
                    label = { Text(label) },
                    modifier = Modifier.testTag("ai_lab_tab_$idx")
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (sectionIndex) {
                0 -> WriterAndVerifySection(
                    viewModel = viewModel,
                    prefs = prefs,
                    aiState = aiState,
                    intentVerify = intentVerify,
                    isIntentVerifying = isIntentVerifying,
                    onOpenCameraOcr = { sectionIndex = 2 }
                )
                1 -> TranslateAndLanguagesSection(
                    viewModel = viewModel,
                    prefs = prefs,
                    downloadedPacks = prefs.downloadedLanguagePacks,
                    aiState = aiState,
                    onOpenCameraOcr = { sectionIndex = 2 }
                )
                2 -> VisionOcrPdfSection(
                    context = context,
                    viewModel = viewModel,
                    cameraOcrEnabled = prefs.cameraOcrEnabled,
                    selectedBitmap = selectedBitmap,
                    docSummary = docSummary,
                    multimodalState = multimodalState
                )
                3 -> StickersAndVoiceSection(
                    context = context,
                    viewModel = viewModel,
                    imageGenState = imageGenState,
                    selectedBitmap = selectedBitmap,
                    voiceState = voiceState
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WriterAndVerifySection(
    viewModel: LipiStudioViewModel,
    prefs: com.example.data.local.KeyboardPreferences,
    aiState: AiLabState,
    intentVerify: Result<com.example.core.ai.IntentAndVerificationResult>?,
    isIntentVerifying: Boolean,
    onOpenCameraOcr: () -> Unit
) {
    val kbState by viewModel.keyboardUiState.collectAsStateWithLifecycle()
    var appliedNotice by remember { mutableStateOf<String?>(null) }
    var showUniversalVoice by remember { mutableStateOf(false) }
    var draftInput by remember { mutableStateOf("") }
    val actions = listOf(
        "Grammar & Spelling", "Spell Fix", "Rewrite", "Formal", "Professional", "Casual",
        "Friendly", "Polite", "Shorten", "Expand", "Summarize", "Creative",
        "Explain", "Improve", "Email Writer"
    )

    if (!prefs.smartReplyEnabled) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("studio_sr_disabled_card")
        ) {
            Text(
                text = "Smart Reply is turned OFF in Settings → Feature Controls.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp)
            )
        }
    } else {
        StudioSmartReplyCard(
            sourceText = kbState.smartReplySourceText,
            isEmail = kbState.smartReplyIsEmail,
            languageChoice = kbState.smartReplyLanguage,
            styleChoice = kbState.smartReplyStyle,
            state = kbState.smartReplyState,
            selectedIndex = kbState.smartReplySelectedIndex,
            onSourceChange = {
                appliedNotice = null
                viewModel.keyboardController.setSmartReplySourceText(it)
            },
            onEmailToggle = { viewModel.keyboardController.setSmartReplyEmailMode(it) },
            onLanguageChange = { viewModel.keyboardController.setSmartReplyLanguage(it) },
            onStyleChange = { viewModel.keyboardController.setSmartReplyStyle(it) },
            onPasteClick = {
                appliedNotice = null
                viewModel.keyboardController.loadAuthorizedContextForSmartReply(viewModel.readClipboardForSmartReply())
            },
            onGenerateClick = { intent ->
                appliedNotice = null
                viewModel.keyboardController.generateSmartReplies(emailIntent = intent)
            },
            onClearClick = {
                appliedNotice = null
                viewModel.keyboardController.clearSmartReply()
            },
            onSelectPreview = { viewModel.keyboardController.selectSmartReplyForPreview(it) },
            onApplyReply = { reply ->
                val ok = viewModel.keyboardController.applySmartReplyText(reply)
                appliedNotice = if (ok) {
                    "Applied reply to Studio Sandbox."
                } else {
                    "Could not apply reply to the active field."
                }
            }
        )
    }

    if (appliedNotice != null) {
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("studio_sr_applied_notice")
        ) {
            Text(
                text = appliedNotice.orEmpty(),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }

    if (prefs.universalVoiceEnabled) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Universal Voice Modes", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Movie, Drama, Video, Meeting, Conversation & Live Translation",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = { showUniversalVoice = true },
                    modifier = Modifier.testTag("ai_lab_tab0_open_uv_btn")
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open")
                }
            }
        }
    }

    if (showUniversalVoice) {
        UniversalVoiceHomeDialog(
            viewModel = viewModel,
            onDismiss = { showUniversalVoice = false },
            onOpenCameraOcrTab = {
                showUniversalVoice = false
                onOpenCameraOcr()
            }
        )
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("LLM Writer, Tone & Self-Verification", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = draftInput,
                onValueChange = { draftInput = it },
                label = { Text("Enter message, email brief, or Banglish/Bangla draft") },
                minLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_writer_input")
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                actions.forEach { mode ->
                    AssistChip(
                        onClick = { viewModel.runAiWriterTask(mode, draftInput) },
                        label = { Text(mode) },
                        leadingIcon = { Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp)) }
                    )
                }
            }
            Button(
                onClick = { viewModel.runIntentAndSelfVerify(draftInput) },
                enabled = !isIntentVerifying,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("intent_verify_btn")
            ) {
                Icon(Icons.Default.Verified, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (isIntentVerifying) "Verifying Draft..." else "Detect Intent & Self-Verify (Structured JSON)")
            }
            if (isIntentVerifying) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }

    AiStateResultCard(aiState)

    intentVerify?.onSuccess { res ->
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Structured Intent & Verification", style = MaterialTheme.typography.titleMedium)
                Text("Intent: ${res.detectedIntent} • Tone: ${res.suggestedTone} • Status: ${res.verificationStatus}", style = MaterialTheme.typography.labelLarge)
                if (res.verificationNotes.isNotBlank()) {
                    Text(res.verificationNotes, style = MaterialTheme.typography.bodyMedium)
                }
                Text(res.improvedDraft, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            }
        }
    }?.onFailure { err ->
        Text("Verification Error: ${err.localizedMessage}", color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun TranslateAndLanguagesSection(
    viewModel: LipiStudioViewModel,
    prefs: com.example.data.local.KeyboardPreferences,
    downloadedPacks: Set<String>,
    aiState: AiLabState,
    onOpenCameraOcr: () -> Unit
) {
    var input by remember { mutableStateOf("Ajke office e important meeting achhe, please prepare the report.") }
    var targetLang by remember { mutableStateOf("Bangla") }
    var langSearch by remember { mutableStateOf("") }
    var showUniversalVoice by remember { mutableStateOf(false) }

    val detected = remember(input) { LanguageDetector.detect(input) }
    val offlineBangla = remember(input) { BanglishTransliterator.transliterateSentence(input) }
    val filteredLangs = remember(langSearch) { LanguageRegistry.search(langSearch).take(30) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Bangla ↔ English ↔ Banglish & 210+ Languages", style = MaterialTheme.typography.titleMedium)
            if (!prefs.translationEnabled) {
                Text(
                    "Translation is turned OFF in Settings → Feature Controls.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("translate_disabled_notice")
                )
            } else {
                Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(8.dp)) {
                    Text(
                        text = "Detected: ${detected.primaryLanguage} (mixed=${detected.isMixedLanguage})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Mixed-language or source text") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text("Instant Offline Banglish Smart Transliteration:", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(offlineBangla, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("Bangla", "English", "Banglish", "Hindi", "Arabic", "Spanish", "French", "Japanese").forEach { lang ->
                        FilterChip(
                            selected = targetLang == lang,
                            onClick = { targetLang = lang },
                            label = { Text(lang) },
                            modifier = Modifier.testTag("target_lang_$lang")
                        )
                    }
                }
                Button(
                    onClick = { viewModel.runTranslation(input, targetLang) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("translate_execute_btn")
                ) {
                    Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Translate to $targetLang")
                }
            }
        }
    }

    AiStateResultCard(aiState)

    if (prefs.universalVoiceEnabled) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("🌍 Sayan Universal Voice", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Real-time multilingual voice translation, two-way interpreter, movie subtitles & meeting summaries with strict privacy controls.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Button(
                    onClick = { showUniversalVoice = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_lab_open_uv_btn")
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Open Universal Voice")
                }
            }
        }
    }

    if (showUniversalVoice) {
        UniversalVoiceHomeDialog(
            viewModel = viewModel,
            onDismiss = { showUniversalVoice = false },
            onOpenCameraOcrTab = {
                showUniversalVoice = false
                onOpenCameraOcr()
            }
        )
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("World & Regional Language Directory (${LanguageRegistry.allLanguages.size} Languages)", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = langSearch,
                onValueChange = { langSearch = it },
                label = { Text("Search 210+ languages (e.g. Sylheti, Bangla, Swahili, Japanese)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            filteredLangs.forEach { lang ->
                val isDownloaded = lang.code in downloadedPacks
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${lang.englishName} (${lang.nativeName})", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text("ISO: ${lang.code} • Script: ${lang.script.name}${if (lang.isRtl) " • RTL" else ""}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = { targetLang = lang.englishName }) {
                        Text("Use", style = MaterialTheme.typography.labelSmall)
                    }
                    Spacer(Modifier.width(6.dp))
                    if (lang.offlinePackAvailable) {
                        AssistChip(
                            onClick = { viewModel.toggleOfflinePack(lang.code) },
                            leadingIcon = {
                                Icon(
                                    if (isDownloaded) Icons.Default.CloudDone else Icons.Default.CloudDownload,
                                    contentDescription = "Mark preferred offline language",
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            label = { Text(if (isDownloaded) "Marked" else "Mark") }
                        )
                    } else {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "Cloud AI",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisionOcrPdfSection(
    context: android.content.Context,
    viewModel: LipiStudioViewModel,
    cameraOcrEnabled: Boolean,
    selectedBitmap: android.graphics.Bitmap?,
    docSummary: String?,
    multimodalState: AiLabState
) {
    if (!cameraOcrEnabled) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("camera_ocr_disabled_card")
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Camera & OCR is turned OFF", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Enable Camera / OCR in Settings → Feature Controls to scan photos or PDFs.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }
    var question by remember { mutableStateOf("Summarize key points and extract text.") }
    var editableOcrText by remember { mutableStateOf("") }
    var insertNotice by remember { mutableStateOf<String?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var pendingCaptureUriString by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCapturePath by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(multimodalState) {
        if (multimodalState is AiLabState.Success) {
            editableOcrText = multimodalState.text
            insertNotice = null
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCaptureUriString?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val tempFile = pendingCapturePath?.let { File(it) }
        pendingCaptureUriString = null
        pendingCapturePath = null
        try {
            if (success && uri != null) {
                val bmp = DocumentMediaLoader.loadBitmapFromUri(context, uri, maxDim = 1600)
                if (bmp != null) {
                    cameraError = null
                    viewModel.setCapturedImageBitmap(bmp)
                } else {
                    cameraError = "OCR_FAILED: Captured image could not be decoded. Try Gallery or retake."
                }
            }
        } finally {
            runCatching { tempFile?.delete() }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            cameraError = null
            viewModel.onPickImage(uri)
        }
    }

    val docPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.onPickDocument(uri)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Multimodal Vision, Screenshot OCR & PDF Understanding", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        try {
                            val dir = File(context.cacheDir, "ocr_captures").apply { mkdirs() }
                            pendingCapturePath?.let { runCatching { File(it).delete() } }
                            val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
                            val uri = FileProvider.getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file
                            )
                            pendingCapturePath = file.absolutePath
                            pendingCaptureUriString = uri.toString()
                            cameraError = null
                            cameraLauncher.launch(uri)
                        } catch (_: ActivityNotFoundException) {
                            cameraError = "No camera app found on this device. Use Gallery instead."
                        } catch (e: SecurityException) {
                            cameraError = "Camera permission blocked: ${e.localizedMessage ?: "denied"}"
                        } catch (e: Exception) {
                            cameraError = "Unable to open camera: ${e.localizedMessage ?: "unknown error"}"
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("camera_capture_btn")
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Camera")
                }
                OutlinedButton(
                    onClick = {
                        photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pick_image_btn")
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Gallery")
                }
                OutlinedButton(
                    onClick = {
                        docPickerLauncher.launch(arrayOf("application/pdf", "text/plain", "text/markdown", "text/csv"))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pick_pdf_btn")
                ) {
                    Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("PDF / Doc")
                }
            }

            cameraError?.let { err ->
                Text(
                    err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.testTag("camera_error_text")
                )
            }

            if (selectedBitmap != null) {
                Image(
                    bitmap = selectedBitmap.asImageBitmap(),
                    contentDescription = "Selected image for vision analysis",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .clip(RoundedCornerShape(12.dp))
                )
            }

            if (docSummary != null) {
                Text(docSummary, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }

            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text("Vision / Document Question") },
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.runMultimodalAnalysis(question, isOcrMode = true) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Extract OCR Text")
                }
                Button(
                    onClick = { viewModel.runMultimodalAnalysis(question, isOcrMode = false) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Analyze Visual/PDF")
                }
            }
        }
    }

    AiStateResultCard(multimodalState)

    if (editableOcrText.isNotBlank()) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("ocr_editable_card")
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Edit Extracted Text & Insert", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = editableOcrText,
                    onValueChange = { editableOcrText = it },
                    minLines = 2,
                    maxLines = 6,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ocr_editable_input")
                )
                Button(
                    onClick = {
                        viewModel.keyboardController.commitTextDirect(editableOcrText)
                        insertNotice = "Inserted OCR text into Studio Sandbox."
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ocr_insert_sandbox_btn")
                ) {
                    Text("Insert to Studio Sandbox")
                }
                insertNotice?.let {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
private fun StickersAndVoiceSection(
    context: android.content.Context,
    viewModel: LipiStudioViewModel,
    imageGenState: ImageGenUiState,
    selectedBitmap: android.graphics.Bitmap?,
    voiceState: VoiceUiState
) {
    var stickerPrompt by remember { mutableStateOf("Cute glowing cyberpunk cat sticker saying ধন্যবাদ, dark navy background") }
    var ttsInput by remember { mutableStateOf("আসসালামু আলাইকুম, Sayan Keyboard is ready!") }
    var voicePermError by remember { mutableStateOf<String?>(null) }

    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val kbState by viewModel.keyboardUiState.collectAsStateWithLifecycle()
    val isTtsSpeaking by viewModel.speechTts.isTtsSpeaking.collectAsStateWithLifecycle()
    val isMicActive by viewModel.speechTts.isMicActive.collectAsStateWithLifecycle()

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voicePermError = null
            viewModel.speechTts.startListening(
                languageTag = prefs.resolveVoiceLocale(kbState.activeLayout),
                silenceTimeoutMs = prefs.voiceSilenceTimeoutSec * 1000L,
                autoStopEnabled = prefs.voiceAutoStopEnabled
            )
        } else {
            voicePermError = "Microphone permission is needed for live speech-to-text."
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Voice Dictation, Commands & TTS", style = MaterialTheme.typography.titleMedium)
            Text("Try commands: \"switch to bangla\", \"calculate 45 * 12\", \"translate to bangla good morning\"", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (granted) {
                            viewModel.speechTts.startListening(
                                languageTag = prefs.resolveVoiceLocale(kbState.activeLayout),
                                silenceTimeoutMs = prefs.voiceSilenceTimeoutSec * 1000L,
                                autoStopEnabled = prefs.voiceAutoStopEnabled
                            )
                        } else {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                    enabled = prefs.voiceEnabled && !isMicActive && voiceState !is VoiceUiState.Processing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (!prefs.voiceEnabled) "Voice Off" else if (isMicActive) "Listening..." else "Speak Now")
                }
                OutlinedButton(
                    onClick = { viewModel.speechTts.stopListening() },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Stop")
                }
            }
            if (voicePermError != null) {
                Text(voicePermError.orEmpty(), color = MaterialTheme.colorScheme.error)
            }
            Text(
                text = when (voiceState) {
                    is VoiceUiState.Idle -> com.example.core.multimodal.voiceStatusLabel(voiceState, isTtsSpeaking)
                    is VoiceUiState.Starting -> "Starting mic..."
                    is VoiceUiState.Listening -> if (isMicActive) "Listening..." else "Starting mic..."
                    is VoiceUiState.Processing -> "Processing..."
                    is VoiceUiState.PartialResult -> if (isMicActive) "Listening... ${voiceState.text}" else "Processing..."
                    is VoiceUiState.FinalResult -> "Recognized: ${voiceState.text}"
                    is VoiceUiState.Error -> voiceState.message
                },
                style = MaterialTheme.typography.labelMedium
            )

            OutlinedTextField(
                value = ttsInput,
                onValueChange = { ttsInput = it },
                label = { Text("Text-to-Speech (TTS) Playback") },
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.speechTts.speak(ttsInput, "en-US") },
                    enabled = prefs.ttsEnabled,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (prefs.ttsEnabled) "Speak EN" else "TTS Off")
                }
                Button(
                    onClick = { viewModel.speechTts.speak(ttsInput, "bn-BD") },
                    enabled = prefs.ttsEnabled,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (prefs.ttsEnabled) "Speak BN" else "TTS Off")
                }
            }
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("AI Sticker & Image Generation", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = stickerPrompt,
                onValueChange = { stickerPrompt = it },
                label = { Text("Describe sticker or image edit") },
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { viewModel.generateStickerImage(stickerPrompt, useSelectedAsBase = false) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Generate Sticker")
                }
                if (selectedBitmap != null) {
                    OutlinedButton(
                        onClick = { viewModel.generateStickerImage(stickerPrompt, useSelectedAsBase = true) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Edit Picked Image")
                    }
                }
            }

            when (imageGenState) {
                is ImageGenUiState.Idle -> {}
                is ImageGenUiState.Loading -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Generating image with AI (30-60s)...")
                    }
                }
                is ImageGenUiState.Success -> {
                    Image(
                        bitmap = imageGenState.bitmap.asImageBitmap(),
                        contentDescription = "Generated AI Sticker",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(14.dp))
                    )
                }
                is ImageGenUiState.Error -> {
                    Text(imageGenState.message, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun AiStateResultCard(state: AiLabState) {
    when (state) {
        is AiLabState.Idle -> {}
        is AiLabState.Loading -> {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp)) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Text("Routing to optimal model...", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        is AiLabState.Streaming -> {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Streaming (${state.route.displayName})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(state.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        is AiLabState.Success -> {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Result via ${state.route.displayName}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Text(state.text, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        is AiLabState.Blocked -> {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(state.reason, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
        }
        is AiLabState.Error -> {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(state.message, modifier = Modifier.padding(14.dp), color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
    }
}
