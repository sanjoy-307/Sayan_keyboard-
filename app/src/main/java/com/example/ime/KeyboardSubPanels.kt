package com.example.ime

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.agent.CalculatorTool
import com.example.core.language.KeyboardLayouts
import com.example.core.language.SwipePoint
import com.example.core.security.KeystoreCryptoEngine
import com.example.data.local.ClipboardItemEntity
import com.example.data.local.KeyboardPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val allInlineAiActions = listOf(
    "Smart Reply", "Rewrite", "Grammar Fix", "Spell Fix", "Translate", "Shorten", "Expand",
    "Summarize", "Formal", "Professional", "Friendly", "Casual", "Polite",
    "Creative", "Explain", "Improve", "Generate Reply", "Banglish", "Verify"
)

@Composable
fun AiCopilotSubPanel(
    uiState: KeyboardUiState,
    preferences: KeyboardPreferences,
    palette: KeyboardPalette,
    onFeedback: () -> Unit,
    controller: KeyboardController,
    onPasteForSmartReply: () -> String? = { null },
    isVaultLocked: Boolean = false
) {
    var askAiInput by remember { mutableStateOf("") }
    val actions = remember(preferences.customAiButtons) {
        (listOf("Smart Reply") + preferences.customAiButtons + allInlineAiActions).distinct()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = uiState.showSmartReplyTab,
                onClick = { onFeedback(); controller.setShowSmartReplyTab(true) },
                colors = imeChipColors(palette),
                label = { Text("Smart Reply", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                modifier = Modifier.testTag("ime_copilot_tab_smart_reply")
            )
            FilterChip(
                selected = !uiState.showSmartReplyTab,
                onClick = { onFeedback(); controller.setShowSmartReplyTab(false) },
                colors = imeChipColors(palette),
                label = { Text("AI Actions", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                modifier = Modifier.testTag("ime_copilot_tab_actions")
            )
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = { onFeedback(); controller.setSubPanel(KeyboardSubPanel.LETTERS) },
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text("Keys", color = palette.accent, fontSize = 11.sp)
            }
        }

        if (uiState.showSmartReplyTab) {
            if (!preferences.smartReplyEnabled) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.keyBg),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "Smart Reply is turned OFF in Settings.",
                        color = palette.textMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("ime_smart_reply_disabled_notice")
                    )
                }
            } else if (isVaultLocked) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.keyBg),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "App Lock is active. Unlock Sayan Keyboard to use Smart Reply.",
                        color = palette.textMuted,
                        fontSize = 12.sp
                    )
                }
            } else {
                ImeSmartReplySection(
                    uiState = uiState,
                    palette = palette,
                    controller = controller,
                    onPasteFromClipboard = onPasteForSmartReply,
                    onFeedback = onFeedback
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = askAiInput,
                    onValueChange = { askAiInput = it },
                    placeholder = { Text("Ask AI or /calc 15% of 45000", fontSize = 12.sp, color = palette.textMuted) },
                    singleLine = true,
                    colors = imeFieldColors(palette),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ime_ask_ai_input")
                )
                Button(
                    onClick = {
                        onFeedback()
                        controller.runInlineAiAction("Ask AI", askAiInput)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("ime_ask_ai_send")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Run Ask AI", tint = palette.onAccent, modifier = Modifier.size(16.dp))
                }
            }

            val visibleActions = remember(actions, preferences.translationEnabled, preferences.smartReplyEnabled) {
                actions.filter { btn ->
                    (btn != "Translate" || preferences.translationEnabled) &&
                        ((btn != "Smart Reply" && btn != "Generate Reply") || preferences.smartReplyEnabled)
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                visibleActions.forEach { btn ->
                    Surface(
                        color = palette.keyBg,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, palette.accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .clickable {
                                onFeedback()
                                if (btn == "Smart Reply") {
                                    controller.setShowSmartReplyTab(true)
                                } else {
                                    controller.runInlineAiAction(btn)
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                if (btn == "Translate") Icons.Default.Translate else Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(btn, color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ClipboardSubPanel(
    clipboardItems: List<ClipboardItemEntity>,
    palette: KeyboardPalette,
    onFeedback: () -> Unit,
    controller: KeyboardController,
    onPinClipboard: (ClipboardItemEntity) -> Unit,
    onDeleteClipboard: (Long) -> Unit,
    onClearUnpinnedClipboard: () -> Unit,
    isVaultLocked: Boolean = false,
    clipboardHistoryEnabled: Boolean = true
) {
    if (!clipboardHistoryEnabled) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(236.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Clipboard History is turned OFF", color = palette.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("Enable Clipboard Features in Settings to save or browse clips.", color = palette.textMuted, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = { controller.setSubPanel(KeyboardSubPanel.LETTERS) }) {
                Text("Back to Keys", color = palette.textPrimary, fontSize = 12.sp)
            }
        }
        return
    }
    if (isVaultLocked) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(236.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Encrypted Clipboard Vault Locked", color = palette.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text("Unlock Sayan Keyboard app to view or paste saved clips.", color = palette.textMuted, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = { controller.setSubPanel(KeyboardSubPanel.LETTERS) }) {
                Text("Back to Keys", color = palette.textPrimary, fontSize = 12.sp)
            }
        }
        return
    }

    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    val scope = rememberCoroutineScope()
    val categories = listOf("All", "Text", "OTP/Masked", "Pinned")

    val activeClipboardItems = remember(clipboardItems, nowMs) {
        clipboardItems.filter { it.isPinned || it.expiresAt == null || it.expiresAt > nowMs }
    }

    val decryptedItems by produceState<List<Pair<ClipboardItemEntity, String>>>(
        initialValue = emptyList(),
        key1 = activeClipboardItems
    ) {
        value = withContext(Dispatchers.IO) {
            activeClipboardItems.map { item ->
                val preview = if (item.isSensitive) {
                    item.previewMasked
                } else {
                    runCatching { KeystoreCryptoEngine.decrypt(item.encryptedContent) }
                        .getOrDefault(KeystoreCryptoEngine.UNAVAILABLE_PLACEHOLDER)
                }
                item to preview
            }
        }
    }

    val filtered = remember(decryptedItems, searchQuery, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        decryptedItems.filter { (item, preview) ->
            val catOk = when (selectedCategory) {
                "Pinned" -> item.isPinned
                "OTP/Masked" -> item.isSensitive
                "Text" -> !item.isSensitive
                else -> true
            }
            val queryOk = q.isEmpty() || preview.lowercase().contains(q)
            catOk && queryOk
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(236.dp)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Encrypted Clipboard Vault", color = palette.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (activeClipboardItems.any { !it.isPinned }) {
                    TextButton(onClick = onClearUnpinnedClipboard) {
                        Text("Clear Unpinned", color = palette.textMuted, fontSize = 12.sp)
                    }
                }
                TextButton(onClick = { controller.setSubPanel(KeyboardSubPanel.LETTERS) }) {
                    Text("Back to Keys", color = palette.textPrimary, fontSize = 12.sp)
                }
            }
        }

        if (activeClipboardItems.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search clips...", fontSize = 11.sp, color = palette.textMuted) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp), tint = palette.textMuted) },
                    singleLine = true,
                    colors = imeFieldColors(palette),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                categories.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        colors = imeChipColors(palette),
                        label = { Text(cat, fontSize = 11.sp) }
                    )
                }
            }
        }

        if (activeClipboardItems.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Clipboard history is empty", color = palette.textMuted, fontSize = 13.sp)
            }
        } else if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("No matching clipboard items", color = palette.textMuted, fontSize = 12.sp)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(filtered, key = { it.first.id }) { (item, displayPreview) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.keyBg)
                            .clickable {
                                onFeedback()
                                if (item.isSensitive) {
                                    scope.launch {
                                        val commitText = withContext(Dispatchers.IO) {
                                            runCatching { KeystoreCryptoEngine.decrypt(item.encryptedContent) }
                                                .getOrDefault(KeystoreCryptoEngine.UNAVAILABLE_PLACEHOLDER)
                                        }
                                        if (commitText != KeystoreCryptoEngine.UNAVAILABLE_PLACEHOLDER) {
                                            controller.commitTextDirect(commitText)
                                        } else {
                                            controller.showInlineStatus("Clipboard item could not be decrypted.")
                                        }
                                        controller.setSubPanel(KeyboardSubPanel.LETTERS)
                                    }
                                } else {
                                    if (displayPreview != KeystoreCryptoEngine.UNAVAILABLE_PLACEHOLDER) {
                                        controller.commitTextDirect(displayPreview)
                                    } else {
                                        controller.showInlineStatus("Clipboard item could not be decrypted.")
                                    }
                                    controller.setSubPanel(KeyboardSubPanel.LETTERS)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = displayPreview,
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            val meta = buildString {
                                append(item.category)
                                if (item.expiresAt != null && !item.isPinned) {
                                    val minsLeft = ((item.expiresAt - nowMs) / 60_000L).coerceAtLeast(1L)
                                    append(" • Auto-deletes in ${minsLeft}m")
                                }
                            }
                            Text(meta, color = palette.textMuted, fontSize = 10.sp)
                        }
                        IconButton(onClick = { onPinClipboard(item) }) {
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = "Pin clip",
                                tint = if (item.isPinned) palette.accent else palette.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(onClick = { onDeleteClipboard(item.id) }) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Delete clip",
                                tint = palette.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EmojiAndSymbolsSubPanel(
    uiState: KeyboardUiState,
    palette: KeyboardPalette,
    onFeedback: () -> Unit,
    controller: KeyboardController
) {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Emoji", "AI Picks", "GIF Cards", "Kaomoji", "Math/Eng", "Currency")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(226.dp)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Emoji, Kaomoji Stickers & Symbols", color = palette.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            TextButton(onClick = { controller.setSubPanel(KeyboardSubPanel.LETTERS) }) {
                Text("ABC", color = palette.textPrimary, fontSize = 12.sp)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tabs.forEachIndexed { idx, label ->
                FilterChip(
                    selected = tab == idx,
                    onClick = { tab = idx },
                    colors = imeChipColors(palette),
                    label = { Text(label, fontSize = 11.sp) }
                )
            }
        }

        if (tab == 2) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(KeyboardLayouts.expressiveGifTemplates) { (title, payload) ->
                    Surface(
                        color = palette.keyBg,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, palette.accent.copy(alpha = 0.3f), RoundedCornerShape(10.dp))
                            .clickable {
                                onFeedback()
                                controller.commitTextDirect("$payload ")
                            }
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(title, color = palette.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(payload, color = palette.textPrimary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        } else {
            val gridItems = when (tab) {
                0 -> KeyboardLayouts.emojiItems
                1 -> uiState.contextualEmojis
                3 -> KeyboardLayouts.kaomojiItems
                4 -> KeyboardLayouts.electricalAndEngineeringSymbols + KeyboardLayouts.mathScienceSymbols
                else -> KeyboardLayouts.currencySymbols
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 54.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(gridItems) { item ->
                    Box(
                        modifier = Modifier
                            .height(48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.keyBg)
                            .clickable {
                                onFeedback()
                                controller.commitTextDirect(item)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = item,
                            fontSize = if (!item.any { it.isLetterOrDigit() } && item.length <= 12) 18.sp else 11.sp,
                            color = palette.textPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ProToolsSubPanel(
    palette: KeyboardPalette,
    onFeedback: () -> Unit,
    controller: KeyboardController,
    initialTab: Int = 0,
    developerToolsEnabled: Boolean = true
) {
    var calcExpr by remember { mutableStateOf("") }
    var calcOutput by remember { mutableStateOf("") }
    var activeToolTab by remember { mutableIntStateOf(initialTab.coerceIn(0, 3)) }
    LaunchedEffect(initialTab) {
        activeToolTab = initialTab.coerceIn(0, 3)
    }
    val toolTabs = listOf("Calculator", "Engineering Ω", "Dev Snippets", "Cursor & Time")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(232.dp)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                toolTabs.forEachIndexed { idx, label ->
                    FilterChip(
                        selected = activeToolTab == idx,
                        onClick = { activeToolTab = idx },
                        colors = imeChipColors(palette),
                        label = { Text(label, fontSize = 11.sp) }
                    )
                }
            }
            TextButton(onClick = { controller.setSubPanel(KeyboardSubPanel.LETTERS) }) {
                Text("ABC", color = palette.accent, fontSize = 12.sp)
            }
        }

        when (activeToolTab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = calcExpr,
                        onValueChange = {
                            calcExpr = it
                            calcOutput = CalculatorTool.evaluate(it).getOrDefault("...")
                        },
                        placeholder = { Text("25*480 or 768 kW × 24 h", fontSize = 11.sp, color = palette.textMuted) },
                        singleLine = true,
                        colors = imeFieldColors(palette),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ime_calc_input")
                    )
                    Button(
                        onClick = {
                            onFeedback()
                            val res = CalculatorTool.evaluate(calcExpr).getOrNull()
                            if (res != null) {
                                controller.commitTextDirect(res)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                        modifier = Modifier.testTag("ime_calc_insert")
                    ) {
                        Icon(Icons.Default.Calculate, contentDescription = "Insert calc", tint = palette.onAccent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(calcOutput.ifBlank { "=" }, color = palette.onAccent, fontSize = 12.sp, maxLines = 1)
                    }
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("25*480", "15% of 45000", "768 kW × 24 h", "sqrt(144)*5").forEach { preset ->
                        Surface(
                            color = palette.keyBg,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable {
                                    calcExpr = preset
                                    calcOutput = CalculatorTool.evaluate(preset).getOrDefault("...")
                                }
                        ) {
                            Text(preset, color = palette.textPrimary, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp))
                        }
                    }
                }
            }
            1 -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 56.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(KeyboardLayouts.electricalAndEngineeringSymbols) { sym ->
                        Box(
                            modifier = Modifier
                                .height(48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(palette.keyBg)
                                .clickable {
                                    onFeedback()
                                    controller.commitTextDirect(sym)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(sym, color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            2 -> {
                if (!developerToolsEnabled) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.keyBg),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Developer Tools are turned OFF in Settings.",
                            color = palette.textMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.testTag("ime_dev_tools_disabled_notice")
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(KeyboardLayouts.developerSnippets) { (lang, snippet) ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.keyBg)
                                    .clickable {
                                        onFeedback()
                                        controller.commitTextDirect(snippet)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Code, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(lang, color = palette.accent, fontWeight = FontWeight.Bold, fontSize = 12.sp, modifier = Modifier.width(56.dp))
                                Text(snippet, color = palette.textPrimary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val cursorBtnColors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.onAccent
                        )
                        Button(
                            onClick = { onFeedback(); controller.onMoveCursor(-1) },
                            colors = cursorBtnColors,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Cursor Left", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Left", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { onFeedback(); controller.onMoveCursor(1) },
                            colors = cursorBtnColors,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Right", fontSize = 12.sp)
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Cursor Right", modifier = Modifier.size(16.dp))
                        }
                        Button(
                            onClick = { onFeedback(); controller.onSelectAll() },
                            colors = cursorBtnColors,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.SelectAll, contentDescription = "Select All", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("All", fontSize = 12.sp)
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val todayDate = remember(activeToolTab) { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) }
                        val timeNow = remember(activeToolTab) { SimpleDateFormat("HH:mm", Locale.US).format(Date()) }
                        Surface(
                            color = palette.keyBg,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .clickable { onFeedback(); controller.commitTextDirect("$todayDate ") }
                        ) {
                            Text("Insert Date ($todayDate)", color = palette.textPrimary, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                        }
                        Surface(
                            color = palette.keyBg,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .minimumInteractiveComponentSize()
                                .clickable { onFeedback(); controller.commitTextDirect("$timeNow ") }
                        ) {
                            Text("Insert Time ($timeNow)", color = palette.textPrimary, fontSize = 12.sp, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HandwritingPadPanel(
    uiState: KeyboardUiState,
    palette: KeyboardPalette,
    onStrokesChanged: (List<List<SwipePoint>>) -> Unit,
    onPickCandidate: (String) -> Unit,
    onClose: () -> Unit
) {
    val strokes = remember { mutableStateListOf<List<SwipePoint>>() }
    val activeStroke = remember { mutableStateListOf<SwipePoint>() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .padding(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (uiState.handwritingCandidates.isEmpty()) {
                    Text("Basic Latin/digit stroke pad (draw below)", color = palette.textMuted, fontSize = 12.sp)
                } else {
                    uiState.handwritingCandidates.forEach { cand ->
                        Surface(
                            color = palette.accent,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable {
                                    onPickCandidate(cand)
                                    strokes.clear()
                                    activeStroke.clear()
                                }
                        ) {
                            Text(
                                text = cand,
                                color = palette.onAccent,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
            Row {
                TextButton(onClick = {
                    strokes.clear()
                    activeStroke.clear()
                    onStrokesChanged(emptyList())
                }) {
                    Text("Clear", color = palette.textMuted, fontSize = 12.sp)
                }
                TextButton(onClick = onClose) {
                    Text("Keys", color = palette.accent, fontSize = 12.sp)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.keyBg)
                .border(1.dp, palette.accent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            activeStroke.clear()
                            activeStroke.add(SwipePoint(offset.x, offset.y))
                        },
                        onDrag = { change, _ ->
                            activeStroke.add(SwipePoint(change.position.x, change.position.y))
                        },
                        onDragEnd = {
                            if (activeStroke.isNotEmpty()) {
                                strokes.add(activeStroke.toList())
                                activeStroke.clear()
                                onStrokesChanged(strokes.toList())
                            }
                        }
                    )
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val drawStroke: (List<SwipePoint>) -> Unit = { pts ->
                    if (pts.size > 1) {
                        val p = Path().apply {
                            moveTo(pts.first().x, pts.first().y)
                            pts.drop(1).forEach { lineTo(it.x, it.y) }
                        }
                        drawPath(p, color = palette.accent, style = Stroke(width = 7f, cap = StrokeCap.Round))
                    }
                }
                strokes.forEach(drawStroke)
                drawStroke(activeStroke)
            }
        }
    }
}

@Composable
private fun imeFieldColors(palette: KeyboardPalette) = OutlinedTextFieldDefaults.colors(
    focusedTextColor = palette.textPrimary,
    unfocusedTextColor = palette.textPrimary,
    cursorColor = palette.accent,
    focusedBorderColor = palette.accent,
    unfocusedBorderColor = palette.borderColor,
    focusedContainerColor = palette.keyBg.copy(alpha = 0.65f),
    unfocusedContainerColor = palette.keyBg.copy(alpha = 0.45f)
)

@Composable
private fun imeChipColors(palette: KeyboardPalette) = FilterChipDefaults.filterChipColors(
    containerColor = palette.specialKeyBg,
    labelColor = palette.textPrimary,
    selectedContainerColor = palette.accent,
    selectedLabelColor = palette.onAccent
)
