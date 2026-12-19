package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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

    var sectionIndex by remember { mutableIntStateOf(0) }
    val sections = listOf("Writer & Verify", "Translate & 200+", "Vision OCR & PDF", "Stickers & Voice")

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
                0 -> WriterAndVerifySection(viewModel, aiState, intentVerify, isIntentVerifying)
                1 -> TranslateAndLanguagesSection(
                    viewModel = viewModel,
                    downloadedPacks = prefs.downloadedLanguagePacks,
                    aiState = aiState,
                    onOpenCameraOcr = { sectionIndex = 2 }
                )
                2 -> VisionOcrPdfSection(
                    context = context,
                    viewModel = viewModel,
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
    aiState: AiLabState,
    intentVerify: Result<com.example.core.ai.IntentAndVerificationResult>?,
    isIntentVerifying: Boolean
) {
    var draftInput by remember { mutableStateOf("") }
    val actions = listOf(
        "Grammar & Spelling", "Spell Fix", "Rewrite", "Formal", "Professional", "Casual",
        "Friendly", "Polite", "Shorten", "Expand", "Summarize", "Creative",
        "Explain", "Improve", "Email Writer", "Smart Reply"
    )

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

    AiStateResultCard(aiState)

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
                                    contentDescription = "Toggle offline pack",
                                    modifier = Modifier.size(15.dp)
                                )
                            },
                            label = { Text(if (isDownloaded) "Offline" else "Pack") }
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
    selectedBitmap: android.graphics.Bitmap?,
    docSummary: String?,
    multimodalState: AiLabState
) {
    var question by remember { mutableStateOf("Summarize key points and extract text.") }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.onPickImage(uri)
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
                        photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("pick_image_btn")
                ) {
                    Icon(Icons.Default.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pick Image/Screenshot")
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
                    Spacer(Modifier.width(6.dp))
                    Text("Pick PDF / Doc")
                }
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

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voicePermError = null
            viewModel.speechTts.startListening("en-US")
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
                        if (granted) viewModel.speechTts.startListening("en-US")
                        else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    enabled = voiceState !is VoiceUiState.Listening &&
                        voiceState !is VoiceUiState.PartialResult &&
                        voiceState !is VoiceUiState.Processing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Start Voice")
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
                    is VoiceUiState.Idle -> "Voice status: Ready"
                    is VoiceUiState.Listening -> "Listening..."
                    is VoiceUiState.Processing -> "Processing speech..."
                    is VoiceUiState.PartialResult -> "Live stream: ${voiceState.text}"
                    is VoiceUiState.FinalResult -> "Recognized: ${voiceState.text}"
                    is VoiceUiState.Error -> "Voice error: ${voiceState.message}"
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
                Button(onClick = { viewModel.speechTts.speak(ttsInput, "en-US") }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Speak EN")
                }
                Button(onClick = { viewModel.speechTts.speak(ttsInput, "bn-BD") }, modifier = Modifier.weight(1f)) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Speak BN")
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
            Text("AI Sticker & Image Generation (Nano Banana 2.1)", style = MaterialTheme.typography.titleMedium)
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
                        Text("Synthesizing image with Nano Banana 2.1 (30-60s)...")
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
