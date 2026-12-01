package com.dom.wikiedge.ui.history

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dom.wikiedge.history.ChatSessionRecord
import com.dom.wikiedge.history.ChatSummaryGenerator
import com.dom.wikiedge.history.HistoryFolder
import com.dom.wikiedge.history.HistoryTopicStack
import com.dom.wikiedge.history.PruneRule
import java.util.Locale
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    onOpenLinkedChat: (String) -> Unit,
    onShowSnackbar: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
    var showManageFoldersSheet by rememberSaveable { mutableStateOf(false) }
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
    val showFolderInlineInRows = state.activeFilter !is FolderFilter.Folder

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
                    Text(
                        text = "History",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
                    }
                    Box {
                        IconButton(onClick = { showOverflowMenu = true }) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "History options",
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("New folder…") },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.CreateNewFolder,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                                onClick = {
                                    showOverflowMenu = false
                                    pendingMoveIdsForNewFolder = emptySet()
                                    showCreateFolderDialog = true
                                },
                            )
                            if (state.folders.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("Manage folders…") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.FolderOpen,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        showManageFoldersSheet = true
                                    },
                                )
                            }
                            if (state.allSessions.isNotEmpty()) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                                )
                                DropdownMenuItem(
                                    text = { Text("Clean up & prune…") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.DeleteSweep,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        showPruneSheet = true
                                    },
                                )
                            }
                        }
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
                placeholder = { Text("Search chats or sources…") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { viewModel.setSearchQuery("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        // Conditional slim folder pill bar — completely hidden when no folders exist.
        if (state.folders.isNotEmpty()) {
            FolderFilterPillBar(
                folders = state.folders,
                allSessions = state.allSessions,
                activeFilter = state.activeFilter,
                onSelectFilter = { viewModel.setFilter(it) },
                onLongPressFolder = { editingFolder = it },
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
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                grouped.forEach { (bucket, bucketStacks) ->
                    item(key = "bucket_$bucket") {
                        Text(
                            text = bucket.uppercase(Locale.US),
                            style = MaterialTheme.typography.labelSmall.copy(
                                letterSpacing = 0.8.sp,
                            ),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                            modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp),
                        )
                    }
                    items(
                        items = bucketStacks,
                        key = { "stack_${it.stackId}" },
                    ) { stack ->
                        if (stack.isStacked) {
                            val allIds = stack.sessions.map { it.id }
                            val allSelected = allIds.all { it in state.selectedSessionIds }
                            val folderName = if (showFolderInlineInRows) {
                                stack.latest.folderId?.let { folderNameById[it] }
                            } else {
                                null
                            }
                            CompactTopicStackRow(
                                stack = stack,
                                folderName = folderName,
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
                                onInspectStack = { viewModel.inspectStack(stack.stackId) },
                                onMergeIntoOne = { viewModel.mergeSessions(allIds.toSet()) },
                                onKeepLatestOnly = { viewModel.keepLatestOnly(stack) },
                            )
                        } else {
                            val session = stack.latest
                            val folderName = if (showFolderInlineInRows) {
                                session.folderId?.let { folderNameById[it] }
                            } else {
                                null
                            }
                            CompactSessionRow(
                                session = session,
                                folderName = folderName,
                                nowMs = nowMs,
                                selectionMode = state.isSelectionMode,
                                isSelected = session.id in state.selectedSessionIds,
                                onClick = {
                                    if (state.isSelectionMode) {
                                        viewModel.toggleSelection(session.id)
                                    } else {
                                        onOpenLinkedChat(session.id)
                                    }
                                },
                                onLongClick = { viewModel.toggleSelection(session.id) },
                                onViewSummary = { viewModel.inspectSession(session.id) },
                                onRename = { renamingSession = session },
                                onMoveToFolder = { showMoveSheetForIds = setOf(session.id) },
                                onDelete = { viewModel.deleteSessions(setOf(session.id)) },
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

    // Manage Folders Sheet
    if (showManageFoldersSheet) {
        ManageFoldersSheet(
            folders = state.folders,
            allSessions = state.allSessions,
            onEditFolder = { folder ->
                showManageFoldersSheet = false
                editingFolder = folder
            },
            onCreateFolder = {
                showManageFoldersSheet = false
                pendingMoveIdsForNewFolder = emptySet()
                showCreateFolderDialog = true
            },
            onDismiss = { showManageFoldersSheet = false },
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
                    placeholder = { Text("e.g. Medical, Survival, Science") },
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

    // Edit / Delete Folder Dialog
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
                        text = "Deleting this folder moves its chats back to Unfiled without deleting them.",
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
        var titleInput by remember(sessionToRename.id) {
            mutableStateOf(ChatSummaryGenerator.formatSessionRowTitle(sessionToRename))
        }
        AlertDialog(
            onDismissRequest = { renamingSession = null },
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    placeholder = { Text(sessionToRename.summary.mainTopic) },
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderFilterPillBar(
    folders: List<HistoryFolder>,
    allSessions: List<ChatSessionRecord>,
    activeFilter: FolderFilter,
    onSelectFilter: (FolderFilter) -> Unit,
    onLongPressFolder: (HistoryFolder) -> Unit,
) {
    val unfiledCount = remember(allSessions) { allSessions.count { it.folderId == null } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SlimFilterPill(
            label = "All",
            count = allSessions.size,
            selected = activeFilter == FolderFilter.All,
            onClick = { onSelectFilter(FolderFilter.All) },
        )
        if (unfiledCount > 0) {
            SlimFilterPill(
                label = "Unfiled",
                count = unfiledCount,
                selected = activeFilter == FolderFilter.Unfiled,
                onClick = { onSelectFilter(FolderFilter.Unfiled) },
            )
        }
        for (folder in folders) {
            val count = allSessions.count { it.folderId == folder.id }
            SlimFilterPill(
                label = folder.name,
                count = count,
                selected = activeFilter == FolderFilter.Folder(folder.id),
                onClick = { onSelectFilter(FolderFilter.Folder(folder.id)) },
                onLongClick = { onLongPressFolder(folder) },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SlimFilterPill(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = if (selected) colorScheme.primaryContainer.copy(alpha = 0.7f) else colorScheme.surface,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(
            width = 0.75.dp,
            color = if (selected) colorScheme.primary.copy(alpha = 0.65f) else colorScheme.outline.copy(alpha = 0.35f),
        ),
        modifier = Modifier.combinedClickable(
            onClick = onClick,
            onLongClick = onLongClick,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) colorScheme.onPrimaryContainer else colorScheme.onSurface,
                maxLines = 1,
            )
            Text(
                text = "$count",
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) {
                    colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                } else {
                    colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                },
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactSessionRow(
    session: ChatSessionRecord,
    folderName: String?,
    nowMs: Long,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onViewSummary: () -> Unit,
    onRename: () -> Unit,
    onMoveToFolder: () -> Unit,
    onDelete: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }

    val rowTitle = remember(session.customTitle, session.summary.mainTopic, session.summary.headline) {
        ChatSummaryGenerator.formatSessionRowTitle(session)
    }
    val timeLabel = remember(session.updatedAtMs, nowMs) {
        ChatSummaryGenerator.formatCompactTimestamp(session.updatedAtMs, nowMs)
    }
    val preview = remember(session, folderName) {
        ChatSummaryGenerator.formatCompactPreview(session, folderName = folderName)
    }

    Surface(
        color = if (isSelected) colorScheme.primaryContainer.copy(alpha = 0.24f) else colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            width = if (isSelected) 1.dp else 0.75.dp,
            color = if (isSelected) colorScheme.primary else colorScheme.outline.copy(alpha = 0.28f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectionMode) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = rowTitle,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        maxLines = 1,
                    )
                }

                if (preview.isNotBlank()) {
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!selectionMode) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Chat actions",
                            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Summary") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                onViewSummary()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Move to folder") },
                            leadingIcon = {
                                Icon(
                                    Icons.AutoMirrored.Rounded.DriveFileMove,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onMoveToFolder()
                            },
                        )
                        HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))
                        DropdownMenuItem(
                            text = { Text("Delete", color = colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.width(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactTopicStackRow(
    stack: HistoryTopicStack,
    folderName: String?,
    nowMs: Long,
    selectionMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onInspectStack: () -> Unit,
    onMergeIntoOne: () -> Unit,
    onKeepLatestOnly: () -> Unit,
) {
    val colorScheme = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }

    val shortTopic = remember(stack.displayTopic) {
        ChatSummaryGenerator.condenseToShortTitle(stack.displayTopic) ?: stack.displayTopic
    }
    val latestTime = remember(stack.latestUpdatedAtMs, nowMs) {
        ChatSummaryGenerator.formatCompactTimestamp(stack.latestUpdatedAtMs, nowMs)
    }
    val preview = remember(stack, folderName) {
        ChatSummaryGenerator.formatStackCompactPreview(stack, folderName = folderName)
    }

    Surface(
        color = if (isSelected) colorScheme.primaryContainer.copy(alpha = 0.24f) else colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            width = if (isSelected) 1.dp else 0.75.dp,
            color = if (isSelected) colorScheme.primary else colorScheme.primary.copy(alpha = 0.36f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selectionMode) {
                Icon(
                    imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (isSelected) colorScheme.primary else colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = shortTopic,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        color = colorScheme.primaryContainer.copy(alpha = 0.75f),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = "×${stack.sessions.size}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = latestTime,
                        style = MaterialTheme.typography.labelSmall,
                        color = colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        maxLines = 1,
                    )
                }

                if (preview.isNotBlank()) {
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!selectionMode) {
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = "Topic group actions",
                            tint = colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("View all ${stack.sessions.size} chats") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
                            },
                            onClick = {
                                menuExpanded = false
                                onInspectStack()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Merge into 1 thread") },
                            leadingIcon = {
                                Icon(
                                    Icons.AutoMirrored.Rounded.MergeType,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onMergeIntoOne()
                            },
                        )
                        HorizontalDivider(color = colorScheme.outline.copy(alpha = 0.35f))
                        DropdownMenuItem(
                            text = { Text("Keep latest only", color = colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onKeepLatestOnly()
                            },
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.width(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManageFoldersSheet(
    folders: List<HistoryFolder>,
    allSessions: List<ChatSessionRecord>,
    onEditFolder: (HistoryFolder) -> Unit,
    onCreateFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Manage folders",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            for (folder in folders) {
                val count = allSessions.count { it.folderId == folder.id }
                Surface(
                    onClick = { onEditFolder(folder) },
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
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = folder.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "$count chat${if (count == 1) "" else "s"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colorScheme.onSurfaceVariant,
                        )
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Edit folder",
                            tint = colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
            Button(
                onClick = onCreateFolder,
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
                    text = ChatSummaryGenerator.formatSessionRowTitle(session),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onRename) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Rename chat")
                }
            }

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
            val shortTopic = ChatSummaryGenerator.condenseToShortTitle(stack.displayTopic) ?: stack.displayTopic
            Text(
                text = "$shortTopic (${stack.sessions.size} chats)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Tap any chat to open it, or merge them chronologically into a single thread.",
                style = MaterialTheme.typography.bodySmall,
                color = colorScheme.onSurfaceVariant,
            )

            for (session in stack.sessions) {
                val ts = ChatSummaryGenerator.formatRelativeTimestamp(session.updatedAtMs, nowMs)
                val folder = session.folderId?.let { folderNameById[it] }
                Surface(
                    onClick = { onOpenLinkedChat(session.id) },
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
                text = "Clean up & prune history",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Merge repeated chats on the same topic or remove old/unfiled entries. Long-press any row to select specific chats.",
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
            tint = colorScheme.primary.copy(alpha = 0.8f),
            modifier = Modifier.size(40.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = when {
                searchActive -> "No matching chats"
                hasAnySessions -> "No chats in this folder"
                else -> "Your chat history lives here"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = when {
                searchActive -> "Try a different topic, keyword, or source."
                hasAnySessions -> "Use any row's menu or long-press rows to move chats into folders."
                else -> "Every conversation saves automatically — tap any row to jump right back in."
            },
            style = MaterialTheme.typography.bodySmall,
            color = colorScheme.onSurfaceVariant,
        )
    }
}
