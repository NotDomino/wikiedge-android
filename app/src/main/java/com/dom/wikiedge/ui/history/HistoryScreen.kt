package com.dom.wikiedge.ui.history

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dom.wikiedge.history.ChatSessionRecord
import com.dom.wikiedge.history.ChatSummaryGenerator
import com.dom.wikiedge.history.HistoryFolder
import com.dom.wikiedge.history.HistoryTopicStack
import com.dom.wikiedge.history.PruneRule
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    onOpenLinkedChat: (String) -> Unit,
    onBackToChat: () -> Unit,
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    var pendingMoveIdsForNewFolder by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showMoveSheetForIds by remember { mutableStateOf<Set<String>?>(null) }
    var showPruneSheet by rememberSaveable { mutableStateOf(false) }
    var editingFolder by remember { mutableStateOf<HistoryFolder?>(null) }
    var renamingSession by remember { mutableStateOf<ChatSessionRecord?>(null) }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage
        if (!msg.isNullOrBlank()) {
            onShowSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    val folderNameById = remember(state.folders) {
        state.folders.associate { it.id to it.name }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        if (state.isSelectionMode) {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { viewModel.clearSelection() }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel selection")
                    }
                },
                title = {
                    Text(
                        text = "${state.selectedSessionIds.size} selected",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                },
                actions = {
                    IconButton(onClick = { showMoveSheetForIds = state.selectedSessionIds }) {
                        Icon(Icons.AutoMirrored.Rounded.DriveFileMove, contentDescription = "Move to folder")
                    }
                    IconButton(onClick = { viewModel.deleteSessions(state.selectedSessionIds) }) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = "Delete selected",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        } else {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "History",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sCount = state.allSessions.size
                        val fCount = state.folders.size
                        Text(
                            text = buildString {
                                append("$sCount summar")
                                append(if (sCount == 1) "y" else "ies")
                                if (fCount > 0) {
                                    append(" · $fCount folder")
                                    if (fCount != 1) append("s")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    if (state.allSessions.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                showSearch = !showSearch
                                if (!showSearch) viewModel.setSearchQuery("")
                            },
                        ) {
                            Icon(
                                imageVector = if (showSearch) Icons.Rounded.Close else Icons.Rounded.Search,
                                contentDescription = "Search history",
                            )
                        }
                        IconButton(onClick = { showPruneSheet = true }) {
                            Icon(
                                imageVector = Icons.Rounded.CleaningServices,
                                contentDescription = "Prune history",
                            )
                        }
                    }
                    IconButton(onClick = onBackToChat) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "Back to Chat",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        }

        AnimatedVisibility(visible = showSearch && !state.isSelectionMode) {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = { viewModel.setSearchQuery(it) },
                placeholder = { Text("Search topics, subtopics, or sources…") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.setSearchQuery("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }

        // Folder filter strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = state.activeFilter == FolderFilter.All,
                onClick = { viewModel.setFilter(FolderFilter.All) },
                label = { Text("All (${state.allSessions.size})") },
            )
            val unfiledCount = state.allSessions.count { it.folderId == null }
            if (state.folders.isNotEmpty() || unfiledCount > 0) {
                FilterChip(
                    selected = state.activeFilter == FolderFilter.Unfiled,
                    onClick = { viewModel.setFilter(FolderFilter.Unfiled) },
                    label = { Text("Unfiled ($unfiledCount)") },
                )
            }
            for (folder in state.folders) {
                val count = state.allSessions.count { it.folderId == folder.id }
                val isSelected = state.activeFilter == FolderFilter.Folder(folder.id)
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        if (isSelected) {
                            editingFolder = folder
                        } else {
                            viewModel.setFilter(FolderFilter.Folder(folder.id))
                        }
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (isSelected) Icons.Rounded.FolderOpen else Icons.Rounded.Folder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text("${folder.name} ($count)") },
                )
            }
            AssistChip(
                onClick = {
                    pendingMoveIdsForNewFolder = emptySet()
                    showCreateFolderDialog = true
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.CreateNewFolder,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = { Text("Folder") },
            )
        }

        val stacks = state.topicStacks
        if (stacks.isEmpty()) {
            HistoryEmptyState(
                hasAnySessions = state.allSessions.isNotEmpty(),
                searchActive = state.searchQuery.isNotBlank(),
            )
        } else {
            val nowMs = remember(stacks) { System.currentTimeMillis() }
            val grouped = remember(stacks, nowMs) {
                stacks.groupBy { ChatSummaryGenerator.formatDateBucket(it.latestUpdatedAtMs, nowMs) }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                grouped.forEach { (bucket, bucketStacks) ->
                    item(key = "bucket_$bucket") {
                        Text(
                            text = bucket,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                    items(
                        items = bucketStacks,
                        key = { "stack_${it.stackId}" },
                    ) { stack ->
                        if (stack.isStacked) {
                            val allIds = stack.sessions.map { it.id }
                            val allSelected = allIds.all { it in state.selectedSessionIds }
                            TopicStackCard(
                                stack = stack,
                                folderName = stack.latest.folderId?.let { folderNameById[it] },
                                nowMs = nowMs,
                                selectionMode = state.isSelectionMode,
                                isSelected = allSelected,
                                onClick = {
                                    if (state.isSelectionMode) {
                                        allIds.forEach { id ->
                                            if (allSelected || id !in state.selectedSessionIds) {
                                                viewModel.toggleSelection(id)
                                            }
                                        }
                                    } else {
                                        viewModel.inspectStack(stack.stackId)
                                    }
                                },
                                onLongClick = {
                                    allIds.forEach { id ->
                                        if (allSelected || id !in state.selectedSessionIds) {
                                            viewModel.toggleSelection(id)
                                        }
                                    }
                                },
                            )
                        } else {
                            val session = stack.latest
                            SessionSummaryCard(
                                session = session,
                                folderName = session.folderId?.let { folderNameById[it] },
                                nowMs = nowMs,
                                selectionMode = state.isSelectionMode,
                                isSelected = session.id in state.selectedSessionIds,
                                onClick = {
                                    if (state.isSelectionMode) {
                                        viewModel.toggleSelection(session.id)
                                    } else {
                                        viewModel.inspectSession(session.id)
                                    }
                                },
                                onLongClick = { viewModel.toggleSelection(session.id) },
                            )
                        }
                    }
                }
                item(key = "history_bottom_spacer") {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }

    // Inspected Topic Stack Sheet (multiple separate chats on the same topic)
    val inspectedStack = state.inspectedStack
    if (inspectedStack != null) {
        TopicStackSheet(
            stack = inspectedStack,
            folderNameById = folderNameById,
            onDismiss = { viewModel.inspectStack(null) },
            onInspectSession = { sessionId -> viewModel.inspectSession(sessionId) },
            onOpenLinkedChat = { sessionId ->
                viewModel.inspectStack(null)
                onOpenLinkedChat(sessionId)
            },
            onMergeIntoOne = {
                viewModel.mergeSessions(inspectedStack.sessions.map { it.id }.toSet())
            },
            onKeepLatestOnly = {
                viewModel.keepLatestOnly(inspectedStack)
            },
        )
    }

    // Inspected Session Summary Sheet
    val inspected = state.inspectedSession
    if (inspected != null) {
        SessionSummarySheet(
            session = inspected,
            folderName = inspected.folderId?.let { folderNameById[it] },
            onDismiss = { viewModel.inspectSession(null) },
            onOpenLinkedChat = {
                viewModel.inspectSession(null)
                onOpenLinkedChat(inspected.id)
            },
            onMoveToFolder = {
                showMoveSheetForIds = setOf(inspected.id)
            },
            onRename = {
                renamingSession = inspected
            },
            onDelete = {
                viewModel.deleteSessions(setOf(inspected.id))
            },
        )
    }

    // Move to Folder Sheet
    val moveIds = showMoveSheetForIds
    if (moveIds != null) {
        MoveToFolderSheet(
            folders = state.folders,
            count = moveIds.size,
            onSelectFolder = { folderId ->
                viewModel.moveSessionsToFolder(moveIds, folderId)
                showMoveSheetForIds = null
            },
            onCreateNewFolder = {
                pendingMoveIdsForNewFolder = moveIds
                showMoveSheetForIds = null
                showCreateFolderDialog = true
            },
            onDismiss = { showMoveSheetForIds = null },
        )
    }

    // Prune History Sheet
    if (showPruneSheet) {
        PruneHistorySheet(
            sessions = state.allSessions,
            duplicateTopicExtraCount = state.duplicateTopicExtraCount,
            onMergeAllDuplicates = {
                viewModel.mergeAllDuplicateTopics()
                showPruneSheet = false
            },
            onPrune = { rule ->
                viewModel.prune(rule)
                showPruneSheet = false
            },
            onDismiss = { showPruneSheet = false },
        )
    }

    // Create Folder Dialog
    if (showCreateFolderDialog) {
        var folderInput by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text("New folder") },
            text = {
                OutlinedTextField(
                    value = folderInput,
                    onValueChange = { folderInput = it },
                    placeholder = { Text("e.g. Medical, Field Survival, Science") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.createFolder(folderInput, pendingMoveIdsForNewFolder)
                        pendingMoveIdsForNewFolder = emptySet()
                        showCreateFolderDialog = false
                    },
                    enabled = folderInput.trim().isNotEmpty(),
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateFolderDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    // Edit / Delete Folder Dialog (tapping an already-selected folder chip)
    val folderToEdit = editingFolder
    if (folderToEdit != null) {
        var renamed by remember(folderToEdit.id) { mutableStateOf(folderToEdit.name) }
        AlertDialog(
            onDismissRequest = { editingFolder = null },
            title = { Text("Manage folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = renamed,
                        onValueChange = { renamed = it },
                        label = { Text("Folder name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "Deleting this folder moves its summaries back to Unfiled without deleting your chats.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameFolder(folderToEdit.id, renamed)
                        editingFolder = null
                    },
                    enabled = renamed.trim().isNotEmpty() && renamed.trim() != folderToEdit.name,
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            viewModel.deleteFolder(folderToEdit.id)
                            editingFolder = null
                        },
                    ) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = { editingFolder = null }) {
                        Text("Cancel")
                    }
                }
            },
        )
    }

    // Rename Session Dialog
    val sessionToRename = renamingSession
    if (sessionToRename != null) {
        var titleInput by remember(sessionToRename.id) { mutableStateOf(sessionToRename.displayHeadline) }
        AlertDialog(
            onDismissRequest = { renamingSession = null },
            title = { Text("Rename summary") },
            text = {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    placeholder = { Text(sessionToRename.summary.headline) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameSession(sessionToRename.id, titleInput)
                        renamingSession = null
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingSession = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun SessionSummaryCard(
    session: ChatSessionRecord,
    folderName: String?,
    nowMs: Long,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val digest = remember(session, nowMs) {
        ChatSummaryGenerator.formatHumanDigest(session, nowMs)
    }
    val timeLabel = remember(session.updatedAtMs, nowMs) {
        ChatSummaryGenerator.formatRelativeTimestamp(session.updatedAtMs, nowMs)
    }

    Surface(
        color = if (isSelected) colorScheme.primaryContainer.copy(alpha = 0.25f) else colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            1.dp,
            if (isSelected) colorScheme.primary else colorScheme.outline.copy(alpha = 0.4f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (selectionMode) {
                        Icon(
                            imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (folderName != null) {
                    Surface(
                        color = colorScheme.secondaryContainer.copy(alpha = 0.75f),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = folderName,
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            Text(
                text = session.displayHeadline,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            Text(
                text = digest,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            if (session.summary.subtopics.isNotEmpty() || session.summary.sourcesUsed.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (sub in session.summary.subtopics.take(3)) {
                        Surface(
                            color = colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                    if (session.summary.sourcesUsed.isNotEmpty()) {
                        val srcCount = session.summary.sourcesUsed.size
                        Surface(
                            color = colorScheme.primaryContainer.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "$srcCount source${if (srcCount == 1) "" else "s"}",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SessionSummarySheet(
    session: ChatSessionRecord,
    folderName: String?,
    onDismiss: () -> Unit,
    onOpenLinkedChat: () -> Unit,
    onMoveToFolder: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme
    val digest = remember(session) { ChatSummaryGenerator.formatHumanDigest(session) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = session.displayHeadline,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRename) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Rename summary")
                }
            }

            // Human-friendly conversational recap box
            Surface(
                color = colorScheme.background,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = digest,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp),
                )
            }

            if (session.summary.subtopics.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Subtopics covered",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (sub in session.summary.subtopics) {
                            Surface(
                                color = colorScheme.surfaceVariant,
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (session.userQuestions.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Questions asked (${session.userQuestions.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurfaceVariant,
                    )
                    for (q in session.userQuestions.take(5)) {
                        Text(
                            text = "• $q",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (session.userQuestions.size > 5) {
                        Text(
                            text = "+${session.userQuestions.size - 5} more questions in linked chat",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            if (session.summary.sourcesUsed.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Offline sources referenced",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (src in session.summary.sourcesUsed.take(6)) {
                            val isMed = src.startsWith("WikiMed", ignoreCase = true)
                            Surface(
                                color = if (isMed) colorScheme.secondaryContainer else colorScheme.primaryContainer,
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text(
                                    text = src,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isMed) colorScheme.onSecondaryContainer else colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))

            Button(
                onClick = onOpenLinkedChat,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Chat,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open linked chat")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onMoveToFolder,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.DriveFileMove,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(folderName ?: "Add to folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = onDelete,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Delete", color = colorScheme.error)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveToFolderSheet(
    folders: List<HistoryFolder>,
    count: Int,
    onSelectFolder: (String?) -> Unit,
    onCreateNewFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Move $count chat${if (count == 1) "" else "s"} to folder",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            OutlinedButton(
                onClick = { onSelectFolder(null) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Unfiled (no folder)")
            }
            for (folder in folders) {
                OutlinedButton(
                    onClick = { onSelectFolder(folder.id) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(folder.name)
                }
            }
            Button(
                onClick = onCreateNewFolder,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("New folder…")
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun TopicStackCard(
    stack: HistoryTopicStack,
    folderName: String?,
    nowMs: Long,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    val latestTime = remember(stack.latestUpdatedAtMs, nowMs) {
        ChatSummaryGenerator.formatRelativeTimestamp(stack.latestUpdatedAtMs, nowMs)
    }
    val subtopics = stack.combinedSubtopics

    Surface(
        color = if (isSelected) colorScheme.primaryContainer.copy(alpha = 0.25f) else colorScheme.surface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(
            1.dp,
            if (isSelected) colorScheme.primary else colorScheme.primary.copy(alpha = 0.45f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (selectionMode) {
                        Icon(
                            imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Layers,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = "Latest: $latestTime",
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        color = colorScheme.primaryContainer,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = "${stack.sessions.size} chats",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                    if (folderName != null) {
                        Surface(
                            color = colorScheme.secondaryContainer.copy(alpha = 0.75f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = folderName,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSecondaryContainer,
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            Text(
                text = stack.displayTopic,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val stackDigest = buildString {
                append("You asked about ${stack.displayTopic} across ${stack.sessions.size} separate chats")
                if (subtopics.isNotEmpty()) {
                    append(", covering ")
                    append(subtopics.take(3).joinToString(", ") { it.replaceFirstChar { c -> c.lowercase(Locale.ROOT) } })
                }
                append(".")
            }
            Text(
                text = stackDigest,
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            if (subtopics.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (sub in subtopics.take(3)) {
                        Surface(
                            color = colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopicStackSheet(
    stack: HistoryTopicStack,
    folderNameById: Map<String, String>,
    onDismiss: () -> Unit,
    onInspectSession: (String) -> Unit,
    onOpenLinkedChat: (String) -> Unit,
    onMergeIntoOne: () -> Unit,
    onKeepLatestOnly: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colorScheme = MaterialTheme.colorScheme
    val nowMs = remember(stack) { System.currentTimeMillis() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "${stack.displayTopic} (${stack.sessions.size} chats)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Tap any chat to jump straight into it, or merge them chronologically into a single thread.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )

            for (session in stack.sessions) {
                val ts = ChatSummaryGenerator.formatRelativeTimestamp(session.updatedAtMs, nowMs)
                val folder = session.folderId?.let { folderNameById[it] }
                Surface(
                    color = colorScheme.background,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = buildString {
                                    append(ts)
                                    append(" · ${session.summary.turnCount} Q")
                                    if (folder != null) append(" · $folder")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = session.userQuestions.firstOrNull() ?: session.displayHeadline,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(
                            onClick = { onInspectSession(session.id) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("Summary", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = { onOpenLinkedChat(session.id) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("Open", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))

            Button(
                onClick = onMergeIntoOne,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.AutoMirrored.Rounded.MergeType, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Merge into 1 thread")
            }

            OutlinedButton(
                onClick = onKeepLatestOnly,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = null,
                    tint = colorScheme.error,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Keep latest only (delete ${stack.sessions.size - 1} older)", color = colorScheme.error)
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PruneHistorySheet(
    sessions: List<ChatSessionRecord>,
    duplicateTopicExtraCount: Int,
    onMergeAllDuplicates: () -> Unit,
    onPrune: (PruneRule) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val now = remember(sessions) { System.currentTimeMillis() }
    val colorScheme = MaterialTheme.colorScheme

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Prune & organize history",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Merge repeated chats on the same topic or remove old/unfiled summaries. Long-press any card to select specific items.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )

            if (duplicateTopicExtraCount > 0) {
                Surface(
                    color = colorScheme.primaryContainer.copy(alpha = 0.35f),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colorScheme.primary.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Merge same-topic chats",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Combine repeated chats on the same topic chronologically without losing messages",
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onMergeAllDuplicates) {
                            Text("Merge ($duplicateTopicExtraCount)", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            for (rule in PruneRule.entries) {
                val matchCount = when (rule) {
                    PruneRule.DEDUPLICATE_KEEP_LATEST -> duplicateTopicExtraCount
                    PruneRule.OLDER_THAN_7_DAYS -> sessions.count { it.updatedAtMs < now - TimeUnit.DAYS.toMillis(7) }
                    PruneRule.OLDER_THAN_30_DAYS -> sessions.count { it.updatedAtMs < now - TimeUnit.DAYS.toMillis(30) }
                    PruneRule.UNFILED_ONLY -> sessions.count { it.folderId == null }
                    PruneRule.ALL -> sessions.size
                }
                Surface(
                    color = colorScheme.background,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rule.label,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = rule.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            onClick = { onPrune(rule) },
                            enabled = matchCount > 0,
                        ) {
                            Text(
                                text = if (matchCount > 0) "Prune ($matchCount)" else "None",
                                color = if (matchCount > 0 && rule == PruneRule.ALL) {
                                    colorScheme.error
                                } else {
                                    colorScheme.primary
                                },
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun HistoryEmptyState(
    hasAnySessions: Boolean,
    searchActive: Boolean,
) {
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Rounded.History,
            contentDescription = null,
            tint = colorScheme.primary,
            modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = when {
                searchActive -> "No matching summaries"
                hasAnySessions -> "No summaries in this folder"
                else -> "Your chat summaries live here"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = when {
                searchActive -> "Try a different topic, subtopic, or wiki source."
                hasAnySessions -> "Open any summary card or long-press cards to organize them into folders."
                else -> "Every chat automatically saves a short summary of what you asked about — with the full conversation linked a tap away."
            },
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )
    }
}
