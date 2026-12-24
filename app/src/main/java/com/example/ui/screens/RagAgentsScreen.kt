package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.security.KeystoreCryptoEngine
import com.example.ui.LipiStudioViewModel

@Composable
fun RagAgentsScreen(
    viewModel: LipiStudioViewModel,
    modifier: Modifier = Modifier
) {
    val notes by viewModel.knowledgeNotes.collectAsStateWithLifecycle()
    val memoryFacts by viewModel.memoryFacts.collectAsStateWithLifecycle()
    val workflows by viewModel.workflows.collectAsStateWithLifecycle()
    val plugins by viewModel.plugins.collectAsStateWithLifecycle()
    val agentReport by viewModel.agentReport.collectAsStateWithLifecycle()
    val isAgentRunning by viewModel.isAgentRunning.collectAsStateWithLifecycle()
    val ragResults by viewModel.ragResults.collectAsStateWithLifecycle()

    var section by remember { mutableIntStateOf(0) }
    val tabs = listOf("Multi-Agent", "RAG & Knowledge Graph", "Workflows & Plugins")

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Memory, RAG & AI Agents", style = MaterialTheme.typography.headlineSmall)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            tabs.forEachIndexed { idx, label ->
                FilterChip(
                    selected = section == idx,
                    onClick = { section = idx },
                    label = { Text(label) },
                    modifier = Modifier.testTag("rag_tab_$idx")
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
        when (section) {
            0 -> {
                var agentQuery by remember { mutableStateOf("/calc (125 * 8) + 250") }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Multi-Agent Console & MoE Model Router", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Use /calc, /rag, or natural multi-step prompts. Sayan AI automatically selects the best available local or cloud capability.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = agentQuery,
                            onValueChange = { agentQuery = it },
                            label = { Text("Agent command or multi-step task") },
                            minLines = 2,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("agent_query_input")
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AssistChip(onClick = { agentQuery = "/calc (1800 / 12) + 45" }, label = { Text("/calc Math") })
                            AssistChip(onClick = { agentQuery = "/rag meeting" }, label = { Text("/rag Vault") })
                            AssistChip(onClick = { agentQuery = "Summarize my schedule and draft a polite Bangla update" }, label = { Text("Multi-step Plan") })
                        }
                        Button(
                            onClick = { viewModel.runAgentTask(agentQuery) },
                            enabled = !isAgentRunning,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("run_agent_btn")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Execute Agent Pipeline")
                        }
                        if (isAgentRunning) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                }

                agentReport?.let { report ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        shape = RoundedCornerShape(18.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Routed: ${report.routeUsed.displayName}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(8.dp)) {
                                    Text(report.verifiedBadge, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                                }
                            }
                            Text(report.finalAnswer, style = MaterialTheme.typography.bodyLarge)
                            Text("Execution Trace:", style = MaterialTheme.typography.labelLarge)
                            report.traces.forEach { step ->
                                Text("• [${step.agentName}] ${step.action} → ${step.output}", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }

            1 -> {
                var noteTitle by remember { mutableStateOf("") }
                var noteBody by remember { mutableStateOf("") }
                var searchQ by remember { mutableStateOf("") }
                var memoryStmt by remember { mutableStateOf("") }

                // Local Semantic RAG
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Encrypted RAG Knowledge Vault", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = noteTitle,
                            onValueChange = { noteTitle = it },
                            label = { Text("Note Title (e.g. Office WiFi / Project Plan)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = noteBody,
                            onValueChange = { noteBody = it },
                            label = { Text("Encrypted Content (stored via AES-256-GCM)") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                viewModel.addKnowledgeNote(noteTitle, noteBody, "personal,vault")
                                noteTitle = ""
                                noteBody = ""
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("add_rag_note_btn")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Encrypt & Index Note")
                        }

                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = searchQ,
                                onValueChange = { searchQ = it },
                                label = { Text("Semantic Search Query") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = { viewModel.searchLocalRag(searchQ) }) {
                                Icon(Icons.Default.Search, contentDescription = "Search RAG", modifier = Modifier.size(18.dp))
                            }
                        }

                        ragResults.forEach { hit ->
                            Surface(color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f), shape = RoundedCornerShape(10.dp)) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text("${hit.title} (score ${(hit.score * 100).toInt()}%)", fontWeight = FontWeight.Bold)
                                    Text(hit.snippet, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }

                        notes.forEach { n ->
                            val dec by produceState(initialValue = "Decrypting...", key1 = n.encryptedBody) {
                                value = withContext(Dispatchers.IO) {
                                    runCatching { KeystoreCryptoEngine.decrypt(n.encryptedBody) }
                                        .getOrDefault(KeystoreCryptoEngine.UNAVAILABLE_PLACEHOLDER)
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(n.title, fontWeight = FontWeight.SemiBold)
                                    Text(dec, maxLines = 2, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { viewModel.deleteKnowledgeNote(n.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete note")
                                }
                            }
                        }
                    }
                }

                // Knowledge Graph & User-Controlled Personal Memory
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Hub, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text("Personal AI Memory & Knowledge Graph", style = MaterialTheme.typography.titleMedium)
                        }
                        OutlinedTextField(
                            value = memoryStmt,
                            onValueChange = { memoryStmt = it },
                            label = { Text("Fact (e.g. Sanjoy prefers Bangla formal replies)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = {
                                viewModel.addMemoryFact(memoryStmt, "Preference")
                                memoryStmt = ""
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Psychology, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Add Memory Node")
                        }

                        memoryFacts.forEach { fact ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${fact.subject} —[${fact.predicate}]→ ${fact.objectValue}", fontWeight = FontWeight.Medium)
                                    Text("Category: ${fact.category} • ${if (fact.userApproved) "Active in AI context" else "Paused by user"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = fact.userApproved,
                                    onCheckedChange = { viewModel.toggleMemoryApproval(fact) }
                                )
                                IconButton(onClick = { viewModel.deleteMemoryFact(fact.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete memory fact")
                                }
                            }
                        }
                    }
                }
            }

            2 -> {
                var wfName by remember { mutableStateOf("") }
                var wfTrigger by remember { mutableStateOf("/custom") }
                var wfTemplate by remember { mutableStateOf("") }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Workflow Automation", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(value = wfName, onValueChange = { wfName = it }, label = { Text("Workflow Name") }, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = wfTrigger, onValueChange = { wfTrigger = it }, label = { Text("Trigger Command") }, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(value = wfTemplate, onValueChange = { wfTemplate = it }, label = { Text("Multi-step Prompt Template") }, modifier = Modifier.fillMaxWidth())
                        Button(
                            onClick = {
                                viewModel.addWorkflowRule(wfName, wfTrigger, wfTemplate)
                                wfName = ""
                                wfTemplate = ""
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Save Workflow")
                        }
                        workflows.forEach { wf ->
                            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${wf.name} (${wf.triggerCommand})", fontWeight = FontWeight.SemiBold)
                                        Text(wf.stepsDescription, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Switch(
                                        checked = wf.enabled,
                                        onCheckedChange = { viewModel.toggleWorkflow(wf) }
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = {
                                            viewModel.runAgentTask(wf.triggerCommand.trim())
                                            section = 0
                                        },
                                        enabled = wf.enabled && !isAgentRunning
                                    ) {
                                        Text("Run")
                                    }
                                    IconButton(onClick = { viewModel.deleteWorkflow(wf.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete workflow")
                                    }
                                }
                            }
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Plugin & Extension Architecture", style = MaterialTheme.typography.titleMedium)
                        plugins.forEach { plugin ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("${plugin.name} (${plugin.commandPrefix})", fontWeight = FontWeight.SemiBold)
                                    Text("${plugin.category} • ${plugin.description}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(
                                    checked = plugin.enabled,
                                    onCheckedChange = { viewModel.togglePlugin(plugin) }
                                )
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
