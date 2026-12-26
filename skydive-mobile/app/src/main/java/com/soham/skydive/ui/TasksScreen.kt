package com.soham.skydive.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.soham.skydive.task.TaskState
import com.soham.skydive.task.TaskStateMachine
import com.soham.skydive.ui.components.ConfirmDestructiveDialog
import com.soham.skydive.ui.components.EmptyStateCard
import com.soham.skydive.ui.components.SectionHeader
import com.soham.skydive.ui.components.StatusPill
import com.soham.skydive.ui.theme.SkydiveThemeTokens

private enum class TaskFilter(val label: String) {
    ALL("All"),
    ACTIVE("Active"),
    WAITING("Waiting"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed/Cancelled"),
}

@Composable
fun TasksScreen(
    tasks: List<TaskUi>,
    actions: SkydiveUiActions,
    modifier: Modifier = Modifier,
) {
    var selectedFilter by remember { mutableStateOf(TaskFilter.ALL) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var taskPendingDelete by remember { mutableStateOf<TaskUi?>(null) }
    var taskPendingFail by remember { mutableStateOf<TaskUi?>(null) }

    val filteredTasks = remember(tasks, selectedFilter) {
        when (selectedFilter) {
            TaskFilter.ALL -> tasks
            TaskFilter.ACTIVE -> tasks.filter { it.state == TaskState.RUNNING || it.state == TaskState.QUEUED || it.state == TaskState.DRAFT }
            TaskFilter.WAITING -> tasks.filter { it.state == TaskState.WAITING_APPROVAL }
            TaskFilter.PAUSED -> tasks.filter { it.state == TaskState.PAUSED }
            TaskFilter.COMPLETED -> tasks.filter { it.state == TaskState.COMPLETED }
            TaskFilter.FAILED -> tasks.filter { it.state == TaskState.FAILED || it.state == TaskState.CANCELLED }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Rounded.Add, contentDescription = "Create task")
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                SectionHeader(
                    title = "Local Tasks",
                    subtitle = "${tasks.count { it.state == TaskState.RUNNING }} running • ${tasks.count { it.state == TaskState.WAITING_APPROVAL }} awaiting approval • ${tasks.count { it.state == TaskState.COMPLETED }} completed",
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TaskFilter.entries.forEach { filter ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = { Text(filter.label) },
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (filteredTasks.isEmpty()) {
                    item(key = "empty_tasks") {
                        EmptyStateCard(
                            icon = Icons.Rounded.TaskAlt,
                            title = if (tasks.isEmpty()) "No tasks yet" else "No tasks match \"${selectedFilter.label}\"",
                            message = "Draft and queued tasks stay honestly marked until actually started and completed. Create a local task to track durable state transitions.",
                            primaryActionLabel = "New Task",
                            onPrimaryAction = { showCreateDialog = true },
                        )
                    }
                } else {
                    items(filteredTasks, key = { it.id }) { task ->
                        TaskLifecycleCard(
                            task = task,
                            onTransition = { target, detail ->
                                actions.onTransitionTask(task.id, task.revision, target, detail)
                            },
                            onRequestFail = { taskPendingFail = task },
                            onRequestDelete = { taskPendingDelete = task },
                        )
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateTaskDialog(
            onCreate = { title, desc, priority ->
                actions.onCreateTask(title, desc, priority)
                showCreateDialog = false
            },
            onDismiss = { showCreateDialog = false },
        )
    }

    taskPendingFail?.let { task ->
        FailTaskDialog(
            taskTitle = task.title,
            onConfirm = { reason ->
                actions.onTransitionTask(task.id, task.revision, TaskState.FAILED, reason)
                taskPendingFail = null
            },
            onDismiss = { taskPendingFail = null },
        )
    }

    taskPendingDelete?.let { task ->
        ConfirmDestructiveDialog(
            title = "Delete task?",
            message = "Permanently remove \"${task.title}\" and its durable event history from this device?",
            confirmLabel = "Delete",
            onConfirm = {
                actions.onDeleteTask(task.id)
                taskPendingDelete = null
            },
            onDismiss = { taskPendingDelete = null },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskLifecycleCard(
    task: TaskUi,
    onTransition: (TaskState, String) -> Unit,
    onRequestFail: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val semantic = SkydiveThemeTokens.colors
    var expandedHistory by remember(task.id) { mutableStateOf(false) }

    val (stateColor, stateBg) = when (task.state) {
        TaskState.DRAFT -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerHigh
        TaskState.QUEUED -> semantic.sky to semantic.skyContainer
        TaskState.RUNNING -> semantic.indigo to semantic.indigoContainer
        TaskState.PAUSED -> semantic.amber to semantic.amberContainer
        TaskState.WAITING_APPROVAL -> semantic.amber to semantic.amberContainer
        TaskState.COMPLETED -> semantic.emerald to semantic.emeraldContainer
        TaskState.FAILED -> semantic.coral to semantic.coralContainer
        TaskState.CANCELLED -> semantic.coral to semantic.coralContainer
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, semantic.subtleBorder),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (task.description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = task.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = task.state.name.replace('_', ' '),
                    contentColor = stateColor,
                    containerColor = stateBg,
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "P${task.priority} • rev ${task.revision}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!task.modelKey.isNullOrBlank()) {
                    Text(
                        text = task.modelKey,
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.sky,
                    )
                }
                if (task.updatedAtLabel.isNotBlank()) {
                    Text(
                        text = task.updatedAtLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (!task.currentStep.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Current step: ${task.currentStep}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.Medium,
                )
            }

            if (!task.outcomeSummary.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Outcome: ${task.outcomeSummary}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (task.state == TaskState.COMPLETED) semantic.emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!task.errorCode.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Error code: ${task.errorCode}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = semantic.coral,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (TaskStateMachine.canTransition(task.state, TaskState.RUNNING)) {
                    Button(
                        onClick = {
                            val label = if (task.state == TaskState.PAUSED) "Resumed by user" else "Started by user"
                            onTransition(TaskState.RUNNING, label)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (task.state == TaskState.PAUSED) "Resume" else "Run")
                    }
                }
                if (TaskStateMachine.canTransition(task.state, TaskState.PAUSED)) {
                    OutlinedButton(
                        onClick = { onTransition(TaskState.PAUSED, "Paused by user") },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Pause")
                    }
                }
                if (TaskStateMachine.canTransition(task.state, TaskState.COMPLETED)) {
                    Button(
                        onClick = { onTransition(TaskState.COMPLETED, "Marked completed after execution") },
                        modifier = Modifier.heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = semantic.emerald,
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Complete")
                    }
                }
                if (TaskStateMachine.canTransition(task.state, TaskState.FAILED)) {
                    OutlinedButton(
                        onClick = onRequestFail,
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Fail")
                    }
                }
                if (TaskStateMachine.canTransition(task.state, TaskState.CANCELLED)) {
                    OutlinedButton(
                        onClick = { onTransition(TaskState.CANCELLED, "Cancelled by user") },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Cancel")
                    }
                }
                if (task.state.isTerminal && TaskStateMachine.canTransition(task.state, TaskState.QUEUED)) {
                    OutlinedButton(
                        onClick = { onTransition(TaskState.QUEUED, "Re-queued by user") },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp),
                    ) {
                        Icon(Icons.Rounded.Replay, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Re-queue")
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(color = semantic.subtleBorder)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { expandedHistory = !expandedHistory },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = if (expandedHistory) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("History (${task.events.size})")
                }
                TextButton(
                    onClick = onRequestDelete,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Delete,
                        contentDescription = null,
                        tint = semantic.coral,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Delete", color = semantic.coral)
                }
            }

            AnimatedVisibility(visible = expandedHistory) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, semantic.subtleBorder),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (task.events.isEmpty()) {
                            Text(
                                text = "No durable events recorded yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            task.events.forEach { ev ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = "rev ${ev.revision} • ${ev.eventType}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = semantic.sky,
                                        )
                                        Text(
                                            text = ev.timestampLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (ev.fromState != null || ev.toState != null) {
                                        Text(
                                            text = "${ev.fromState?.name ?: "—"} → ${ev.toState?.name ?: "—"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                    }
                                    if (ev.detail.isNotBlank()) {
                                        Text(
                                            text = ev.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
}

@Composable
private fun CreateTaskDialog(
    onCreate: (title: String, description: String, priority: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var priority by remember { mutableIntStateOf(10) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Local Task") },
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
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Priority:", style = MaterialTheme.typography.labelLarge)
                    listOf(1 to "High", 10 to "Normal", 20 to "Low").forEach { (value, label) ->
                        FilterChip(
                            selected = priority == value,
                            onClick = { priority = value },
                            label = { Text(label) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onCreate(title.trim(), description.trim(), priority) },
                enabled = title.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun FailTaskDialog(
    taskTitle: String,
    onConfirm: (reason: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var reason by remember { mutableStateOf("Marked failed by user") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mark \"$taskTitle\" failed") },
        text = {
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it },
                label = { Text("Failure reason") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(reason.trim().ifBlank { "Marked failed by user" }) },
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = SkydiveThemeTokens.colors.coral,
                    contentColor = Color.White,
                ),
            ) {
                Text("Mark Failed")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel")
            }
        },
    )
}
