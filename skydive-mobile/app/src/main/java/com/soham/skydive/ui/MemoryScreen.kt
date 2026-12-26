package com.soham.skydive.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.soham.skydive.storage.MemorySource
import com.soham.skydive.ui.components.ConfirmDestructiveDialog
import com.soham.skydive.ui.components.EmptyStateCard
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.theme.SkydiveThemeTokens

@Composable
fun MemoryScreen(
    query: String,
    memories: List<MemoryItemUi>,
    conversations: List<ConversationSummaryUi>,
    actions: SkydiveUiActions,
    modifier: Modifier = Modifier,
) {
    val semantic = SkydiveThemeTokens.colors
    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showClearMemoriesConfirm by remember { mutableStateOf(false) }
    var showClearHistoryConfirm by remember { mutableStateOf(false) }
    var pendingDeleteMemory by remember { mutableStateOf<MemoryItemUi?>(null) }
    var pendingDeleteConversation by remember { mutableStateOf<ConversationSummaryUi?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        // Search bar + export/clear toolbar
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = actions::onMemorySearchChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("Search local memory (FTS keyword)…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { actions.onMemorySearchChange("") }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                shape = RoundedCornerShape(16.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = actions::onExportMemoryJson,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export JSON", maxLines = 1)
                }
                if (selectedTab == 0) {
                    Button(
                        onClick = { showAddDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Memory", maxLines = 1)
                    }
                } else {
                    OutlinedButton(
                        onClick = { showClearHistoryConfirm = true },
                        enabled = conversations.isNotEmpty(),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Clear History", maxLines = 1)
                    }
                }
            }
        }

        TabRow(
            selectedTabIndex = selectedTab,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                text = { Text("Memories (${memories.size})") },
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                text = { Text("Conversations (${conversations.size})") },
            )
        }

        if (selectedTab == 0) {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (memories.isNotEmpty()) {
                    item(key = "clear_mem_row") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = { showClearMemoriesConfirm = true },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(Icons.Rounded.DeleteSweep, contentDescription = null, tint = semantic.coral, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Clear all memory", color = semantic.coral)
                            }
                        }
                    }
                }

                if (memories.isEmpty()) {
                    item(key = "empty_memories") {
                        EmptyStateCard(
                            icon = Icons.Rounded.Psychology,
                            title = if (query.isBlank()) "No explicit memories stored" else "No matches for \"$query\"",
                            message = "All memories live locally in SQLite with FTS4 search. Add facts or preferences explicitly so you stay in full control.",
                            primaryActionLabel = "Add Memory",
                            onPrimaryAction = { showAddDialog = true },
                        )
                    }
                } else {
                    items(memories, key = { it.memoryKey }) { item ->
                        MemoryItemCard(
                            item = item,
                            onDelete = { pendingDeleteMemory = item },
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (conversations.isEmpty()) {
                    item(key = "empty_conversations") {
                        EmptyStateCard(
                            icon = Icons.Rounded.Forum,
                            title = "No saved conversations",
                            message = "Your local chat sessions will appear here and stay strictly on this device.",
                        )
                    }
                } else {
                    items(conversations, key = { it.id }) { convo ->
                        ConversationRowCard(
                            conversation = convo,
                            onOpen = { actions.onOpenConversation(convo.id) },
                            onDelete = { pendingDeleteConversation = convo },
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddMemoryDialog(
            onSave = { title, content, tags, pinned ->
                actions.onAddMemory(title, content, tags, pinned)
                showAddDialog = false
            },
            onDismiss = { showAddDialog = false },
        )
    }

    pendingDeleteMemory?.let { item ->
        ConfirmDestructiveDialog(
            title = "Delete memory item?",
            message = "Remove \"${item.title}\" permanently from local memory?",
            confirmLabel = "Delete",
            onConfirm = {
                actions.onDeleteMemory(item.memoryKey)
                pendingDeleteMemory = null
            },
            onDismiss = { pendingDeleteMemory = null },
        )
    }

    pendingDeleteConversation?.let { convo ->
        ConfirmDestructiveDialog(
            title = "Delete conversation?",
            message = "Delete \"${convo.title}\" and all ${convo.messageCount} messages from local storage?",
            confirmLabel = "Delete",
            onConfirm = {
                actions.onDeleteConversation(convo.id)
                pendingDeleteConversation = null
            },
            onDismiss = { pendingDeleteConversation = null },
        )
    }

    if (showClearMemoriesConfirm) {
        ConfirmDestructiveDialog(
            title = "Clear all local memory?",
            message = "This permanently deletes all ${memories.size} stored memory items and resets the FTS index. Export JSON first if you want a backup.",
            confirmLabel = "Clear All",
            onConfirm = {
                actions.onClearMemories()
                showClearMemoriesConfirm = false
            },
            onDismiss = { showClearMemoriesConfirm = false },
        )
    }

    if (showClearHistoryConfirm) {
        ConfirmDestructiveDialog(
            title = "Clear conversation history?",
            message = "This permanently deletes all ${conversations.size} local conversations and their messages.",
            confirmLabel = "Clear History",
            onConfirm = {
                actions.onClearConversationHistory()
                showClearHistoryConfirm = false
            },
            onDismiss = { showClearHistoryConfirm = false },
        )
    }
}

@Composable
private fun MemoryItemCard(
    item: MemoryItemUi,
    onDelete: () -> Unit,
) {
    val semantic = SkydiveThemeTokens.colors
    val (sourceColor, sourceBg) = when (item.source) {
        MemorySource.USER_EXPLICIT -> semantic.emerald to semantic.emeraldContainer
        MemorySource.TASK_OUTCOME -> semantic.sky to semantic.skyContainer
        MemorySource.CONVERSATION_DERIVED -> semantic.indigo to semantic.indigoContainer
        MemorySource.SYSTEM_PREFERENCE -> semantic.amber to semantic.amberContainer
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, semantic.subtleBorder),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.pinned) {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = "Pinned",
                            tint = semantic.sky,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = "Delete memory",
                        tint = semantic.coral,
                    )
                }
            }
            Text(
                text = item.content,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    text = item.source.name.replace('_', ' '),
                    contentColor = sourceColor,
                    containerColor = sourceBg,
                )
                Text(
                    text = item.timestampLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (item.tags.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Tags: ${item.tags}",
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.sky,
                )
            }
        }
    }
}

@Composable
private fun ConversationRowCard(
    conversation: ConversationSummaryUi,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val semantic = SkydiveThemeTokens.colors
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, semantic.subtleBorder),
        onClick = onOpen,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${conversation.messageCount} messages" +
                        (conversation.modelLabel?.let { " • $it" } ?: "") +
                        (if (conversation.updatedAtLabel.isNotBlank()) " • ${conversation.updatedAtLabel}" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = "Delete conversation",
                    tint = semantic.coral,
                )
            }
        }
    }
}

@Composable
private fun AddMemoryDialog(
    onSave: (title: String, content: String, tags: String, pinned: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var content by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var pinned by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Local Memory") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Content") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text("Tags (comma-separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Checkbox(checked = pinned, onCheckedChange = { pinned = it })
                    Text("Pin this memory", style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title.trim(), content.trim(), tags.trim(), pinned) },
                enabled = title.isNotBlank() && content.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        },
    )
}
