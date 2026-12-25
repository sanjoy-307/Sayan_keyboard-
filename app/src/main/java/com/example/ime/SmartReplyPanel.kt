package com.example.ime

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.MarkChatUnread
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.platform.LocalContext
import com.example.BuildConfig
import com.example.core.ai.EmailQuickIntent
import com.example.core.ai.ReplyLanguageChoice
import com.example.core.ai.ReplyStyleChoice
import com.example.core.ai.SmartReplyUiState
import com.example.core.ai.readLocalAppCheckDebugToken

@Composable
fun ImeSmartReplySection(
    uiState: KeyboardUiState,
    palette: KeyboardPalette,
    controller: KeyboardController,
    onPasteFromClipboard: () -> String?,
    onFeedback: () -> Unit
) {
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = palette.specialKeyBg,
        labelColor = palette.textPrimary,
        selectedContainerColor = palette.accent,
        selectedLabelColor = palette.onAccent
    )
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedTextColor = palette.textPrimary,
        unfocusedTextColor = palette.textPrimary,
        cursorColor = palette.accent,
        focusedBorderColor = palette.accent,
        unfocusedBorderColor = palette.borderColor,
        focusedContainerColor = palette.keyBg.copy(alpha = 0.7f),
        unfocusedContainerColor = palette.keyBg.copy(alpha = 0.5f)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 280.dp)
            .verticalScroll(rememberScrollState())
            .padding(bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Context type toggle (SMS/Chat vs Email) + Paste Authorized Text button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = !uiState.smartReplyIsEmail,
                onClick = { onFeedback(); controller.setSmartReplyEmailMode(false) },
                colors = chipColors,
                leadingIcon = { Icon(Icons.Default.MarkChatUnread, contentDescription = null, modifier = Modifier.size(14.dp)) },
                label = { Text("SMS/Chat", fontSize = 11.sp) },
                modifier = Modifier.testTag("ime_smart_reply_sms_chip")
            )
            FilterChip(
                selected = uiState.smartReplyIsEmail,
                onClick = { onFeedback(); controller.setSmartReplyEmailMode(true) },
                colors = chipColors,
                leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, modifier = Modifier.size(14.dp)) },
                label = { Text("Email", fontSize = 11.sp) },
                modifier = Modifier.testTag("ime_smart_reply_email_chip")
            )
            Spacer(Modifier.weight(1f))
            if (uiState.smartReplySourceText.isNotBlank() || uiState.smartReplyState !is SmartReplyUiState.Idle) {
                TextButton(
                    onClick = {
                        onFeedback()
                        controller.clearSmartReply()
                    },
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("ime_smart_reply_clear_btn")
                ) {
                    Text("Clear", color = palette.textMuted, fontSize = 10.sp)
                }
            }
            OutlinedButton(
                onClick = {
                    onFeedback()
                    controller.loadAuthorizedContextForSmartReply(onPasteFromClipboard())
                },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("ime_smart_reply_paste_btn")
            ) {
                Icon(Icons.Default.ContentPaste, contentDescription = "Paste message", tint = palette.accent, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Paste", color = palette.textPrimary, fontSize = 10.sp)
            }
        }

        // Message input + Generate button
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = uiState.smartReplySourceText,
                onValueChange = { controller.setSmartReplySourceText(it) },
                placeholder = {
                    Text(
                        "Select/Share or paste message text…",
                        fontSize = 11.sp,
                        color = palette.textMuted
                    )
                },
                maxLines = 2,
                colors = fieldColors,
                modifier = Modifier
                    .weight(1f)
                    .testTag("ime_smart_reply_input")
            )
            Button(
                onClick = {
                    onFeedback()
                    controller.generateSmartReplies()
                },
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("ime_smart_reply_generate_btn")
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = "Generate Smart Reply", tint = palette.onAccent, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Reply", color = palette.onAccent, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Language + Style selectors
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ReplyLanguageChoice.entries.forEach { lang ->
                FilterChip(
                    selected = uiState.smartReplyLanguage == lang,
                    onClick = { onFeedback(); controller.setSmartReplyLanguage(lang) },
                    colors = chipColors,
                    label = { Text(lang.label, fontSize = 10.sp) },
                    modifier = Modifier.testTag("ime_sr_lang_${lang.name.lowercase()}")
                )
            }
            ReplyStyleChoice.entries.drop(1).forEach { style ->
                FilterChip(
                    selected = uiState.smartReplyStyle == style,
                    onClick = {
                        onFeedback()
                        controller.setSmartReplyStyle(
                            if (uiState.smartReplyStyle == style) ReplyStyleChoice.AUTO else style
                        )
                    },
                    colors = chipColors,
                    label = { Text(style.label, fontSize = 10.sp) },
                    modifier = Modifier.testTag("ime_sr_style_${style.name.lowercase()}")
                )
            }
        }

        // Email quick actions
        if (uiState.smartReplyIsEmail) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                EmailQuickIntent.entries.forEach { intent ->
                    Surface(
                        color = palette.keyBg,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .border(1.dp, palette.accent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .clickable {
                                onFeedback()
                                controller.generateSmartReplies(emailIntent = intent)
                            }
                    ) {
                        Text(
                            text = intent.label,
                            color = palette.textPrimary,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        // State results
        when (val st = uiState.smartReplyState) {
            is SmartReplyUiState.Idle -> {
                Text(
                    "Privacy: Select/Share the message text to Sayan Keyboard for Smart Reply. No background message reading.",
                    color = palette.textMuted,
                    fontSize = 10.sp
                )
            }
            is SmartReplyUiState.Loading -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = palette.accent)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Generating contextual replies with Sayan AI…", color = palette.textMuted, fontSize = 10.sp)
                    TextButton(
                        onClick = { onFeedback(); controller.cancelSmartReplyRequest() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("ime_smart_reply_cancel_btn")
                    ) {
                        Text("Cancel", color = palette.accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            is SmartReplyUiState.Blocked -> {
                Surface(
                    color = palette.keyBg,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, palette.accent.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .testTag("ime_smart_reply_blocked")
                ) {
                    Text(st.reason, color = palette.accent, fontSize = 10.sp, modifier = Modifier.padding(8.dp))
                }
            }
            is SmartReplyUiState.Error -> {
                val ctx = LocalContext.current
                val isAppCheckErr = remember(st.message) {
                    val lower = st.message.lowercase()
                    "403" in lower || "app check" in lower || "attestation" in lower
                }
                var tokenCopied by remember { mutableStateOf(false) }
                Surface(
                    color = palette.keyBg,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, palette.accent.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .testTag("ime_smart_reply_error")
                ) {
                    Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = st.message,
                                color = palette.accent,
                                fontSize = 10.sp,
                                lineHeight = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (uiState.smartReplySourceText.isNotBlank()) {
                                OutlinedButton(
                                    onClick = {
                                        onFeedback()
                                        controller.generateSmartReplies()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("ime_smart_reply_retry_btn")
                                ) {
                                    Text("Retry", color = palette.accent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        if (BuildConfig.DEBUG && isAppCheckErr) {
                            val token = remember(ctx) { readLocalAppCheckDebugToken(ctx) }
                            if (!token.isNullOrBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "DEBUG: Register App Check token in Firebase Console.",
                                        color = palette.textMuted,
                                        fontSize = 9.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            val cm = ctx.getSystemService(ClipboardManager::class.java)
                                            cm?.setPrimaryClip(ClipData.newPlainText("App Check Debug Token", token))
                                            tokenCopied = true
                                        },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Text(if (tokenCopied) "Copied" else "Copy Token", color = palette.textPrimary, fontSize = 9.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            is SmartReplyUiState.Success -> {
                Text(
                    "${st.response.detectedLanguage} • ${st.response.messageIntent} • ${st.response.recommendedTone}",
                    color = palette.accent,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
                st.response.replies.forEachIndexed { idx, opt ->
                    val isSelected = uiState.smartReplySelectedIndex == idx
                    Surface(
                        color = if (isSelected) palette.accent.copy(alpha = 0.16f) else palette.keyBg,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                color = if (isSelected) palette.accent else palette.borderColor,
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable {
                                onFeedback()
                                controller.selectSmartReplyForPreview(idx)
                            }
                            .testTag("ime_smart_reply_option_$idx")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "${opt.label} • ${opt.tone} (${opt.language})",
                                    color = palette.accent,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    opt.text,
                                    color = palette.textPrimary,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = {
                                    onFeedback()
                                    controller.applySmartReplyText(opt.text)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = palette.accent),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("ime_smart_reply_apply_$idx")
                            ) {
                                Text("Apply", color = palette.onAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioSmartReplyCard(
    sourceText: String,
    isEmail: Boolean,
    languageChoice: ReplyLanguageChoice,
    styleChoice: ReplyStyleChoice,
    state: SmartReplyUiState,
    selectedIndex: Int?,
    onSourceChange: (String) -> Unit,
    onEmailToggle: (Boolean) -> Unit,
    onLanguageChange: (ReplyLanguageChoice) -> Unit,
    onStyleChange: (ReplyStyleChoice) -> Unit,
    onPasteClick: () -> Unit,
    onGenerateClick: (EmailQuickIntent?) -> Unit,
    onClearClick: () -> Unit,
    onSelectPreview: (Int) -> Unit,
    onApplyReply: (String) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("studio_smart_reply_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("AI Smart Reply & Email Assistant", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (sourceText.isNotBlank() || state !is SmartReplyUiState.Idle) {
                    TextButton(onClick = onClearClick) { Text("Clear") }
                }
            }
            Text(
                "Privacy: Select or Share any SMS, WhatsApp, Messenger, or Email text to Sayan Keyboard, or paste it below. Private messages are never read in the background.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = !isEmail,
                    onClick = { onEmailToggle(false) },
                    leadingIcon = { Icon(Icons.Default.MarkChatUnread, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("SMS / Chat") },
                    modifier = Modifier.testTag("studio_sr_mode_sms")
                )
                FilterChip(
                    selected = isEmail,
                    onClick = { onEmailToggle(true) },
                    leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Email Reply") },
                    modifier = Modifier.testTag("studio_sr_mode_email")
                )
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = onPasteClick, modifier = Modifier.testTag("studio_sr_paste_btn")) {
                    Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Paste")
                }
            }

            OutlinedTextField(
                value = sourceText,
                onValueChange = onSourceChange,
                label = { Text(if (isEmail) "Paste incoming email text" else "Paste incoming SMS / chat message") },
                placeholder = { Text("e.g. কাল কি অফিসে আসবেন? / Please send me the report.") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("studio_sr_input")
            )

            Text("Reply Language", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ReplyLanguageChoice.entries.forEach { lang ->
                    FilterChip(
                        selected = languageChoice == lang,
                        onClick = { onLanguageChange(lang) },
                        label = { Text(lang.label) },
                        modifier = Modifier.testTag("studio_sr_lang_${lang.name.lowercase()}")
                    )
                }
            }

            Text("Reply Style", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ReplyStyleChoice.entries.forEach { style ->
                    FilterChip(
                        selected = styleChoice == style,
                        onClick = { onStyleChange(style) },
                        label = { Text(style.label) },
                        modifier = Modifier.testTag("studio_sr_style_${style.name.lowercase()}")
                    )
                }
            }

            if (isEmail) {
                Text("Email Response Actions", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    EmailQuickIntent.entries.forEach { intent ->
                        OutlinedButton(
                            onClick = { onGenerateClick(intent) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("studio_sr_email_${intent.name.lowercase()}")
                        ) {
                            Text(intent.label, fontSize = 12.sp)
                        }
                    }
                }
            }

            Button(
                onClick = { onGenerateClick(null) },
                enabled = state !is SmartReplyUiState.Loading,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("smart_reply_generate_btn")
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state is SmartReplyUiState.Loading) "Generating Smart Replies..." else "Generate Smart Replies")
            }

            when (state) {
                is SmartReplyUiState.Idle -> {
                    Text(
                        "Select, Share or Paste the message text to generate Smart Reply.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                is SmartReplyUiState.Loading -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is SmartReplyUiState.Blocked -> {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("studio_sr_blocked")
                    ) {
                        Text(state.reason, color = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
                    }
                }
                is SmartReplyUiState.Error -> {
                    val ctx = LocalContext.current
                    val isAppCheckErr = remember(state.message) {
                        val lower = state.message.lowercase()
                        "403" in lower || "app check" in lower || "attestation" in lower
                    }
                    var tokenCopied by remember { mutableStateOf(false) }
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("studio_sr_error")
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                state.message,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (BuildConfig.DEBUG && isAppCheckErr) {
                                val token = remember(ctx) { readLocalAppCheckDebugToken(ctx) }
                                if (!token.isNullOrBlank()) {
                                    Text(
                                        "Debug sideload detected: Register this device's App Check debug token in Firebase Console → App Check → Manage debug tokens.",
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                    OutlinedButton(
                                        onClick = {
                                            val cm = ctx.getSystemService(ClipboardManager::class.java)
                                            cm?.setPrimaryClip(ClipData.newPlainText("App Check Debug Token", token))
                                            tokenCopied = true
                                        },
                                        modifier = Modifier.testTag("studio_sr_copy_debug_token_btn")
                                    ) {
                                        Text(if (tokenCopied) "Debug Token Copied" else "Copy App Check Debug Token")
                                    }
                                }
                            }
                            if (sourceText.isNotBlank()) {
                                OutlinedButton(
                                    onClick = { onGenerateClick(null) },
                                    modifier = Modifier.testTag("studio_sr_retry_btn")
                                ) {
                                    Text("Retry Smart Reply")
                                }
                            }
                        }
                    }
                }
                is SmartReplyUiState.Success -> {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "Detected: ${state.response.detectedLanguage} • Intent: ${state.response.messageIntent} • Tone: ${state.response.recommendedTone}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            if (state.response.senderAsk.isNotBlank()) {
                                Text("Sender wants: ${state.response.senderAsk}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    state.response.replies.forEachIndexed { idx, opt ->
                        val isSelected = selectedIndex == idx
                        Surface(
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { onSelectPreview(idx) }
                                .testTag("studio_sr_option_$idx")
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        "${opt.label} • ${opt.tone} (${opt.language})",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Button(
                                        onClick = { onApplyReply(opt.text) },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.testTag("studio_sr_apply_$idx")
                                    ) {
                                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Apply")
                                    }
                                }
                                Text(opt.text, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }

                    // Preview -> Edit -> Apply inline editor for the selected reply / email draft
                    val selectedOpt = selectedIndex?.let { state.response.replies.getOrNull(it) }
                    if (selectedOpt != null) {
                        var editableDraft by remember(selectedOpt.text, selectedIndex) {
                            mutableStateOf(selectedOpt.text)
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("studio_sr_edit_box")
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    "Preview & Edit Draft (${selectedOpt.label})",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                OutlinedTextField(
                                    value = editableDraft,
                                    onValueChange = { editableDraft = it },
                                    minLines = 2,
                                    maxLines = 5,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("studio_sr_edit_input")
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    Button(
                                        onClick = { onApplyReply(editableDraft) },
                                        enabled = editableDraft.isNotBlank(),
                                        modifier = Modifier.testTag("studio_sr_apply_edited_btn")
                                    ) {
                                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Apply Edited")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
