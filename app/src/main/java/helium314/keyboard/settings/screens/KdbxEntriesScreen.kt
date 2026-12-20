// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.BackButton
import helium314.keyboard.latin.utils.CloseIcon
import helium314.keyboard.latin.utils.SearchIcon
import helium314.keyboard.security.vault.data.SecurityVaultDao
import helium314.keyboard.security.vault.data.VaultReadResult
import helium314.keyboard.security.vault.data.VaultEntryEntity
import helium314.keyboard.security.vault.data.VaultGroupEntity
import helium314.keyboard.settings.dialogs.VaultFolderNameDialog
import helium314.keyboard.settings.dialogs.VaultFolderPickerDialog
import helium314.keyboard.settings.dialogs.buildVaultBreadcrumbPath
import helium314.keyboard.settings.dialogs.buildVaultFolderHierarchy
import helium314.keyboard.settings.dialogs.formatVaultGroupPath
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * KeePassDX-style Security Vault browser:
 * - Drill-down folder navigation with interactive breadcrumbs
 * - Speed-Dial + FAB for creating entries or folders in the active folder
 * - Long-press multi-select mode with Contextual Action Bar (Select All, Rename, Move, Delete)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KdbxEntriesScreen(
    onClickAddEntry: (String?) -> Unit,
    onClickEditEntry: (String) -> Unit,
    onClickBack: () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val dao = remember { SecurityVaultDao.getInstance(context) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var groups by remember { mutableStateOf<List<VaultGroupEntity>>(emptyList()) }
    var entries by remember { mutableStateOf<List<VaultEntryEntity>>(emptyList()) }
    var bookmarkedEntryUuids by remember { mutableStateOf<Set<String>>(emptySet()) }
    var vaultReadError by remember { mutableStateOf(false) }

    var currentGroupUuid by rememberSaveable { mutableStateOf<String?>(null) }
    var isSearchActive by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    var selectedEntryUuids by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedGroupUuids by remember { mutableStateOf<Set<String>>(emptySet()) }

    var isFabExpanded by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var renamingGroup by remember { mutableStateOf<VaultGroupEntity?>(null) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    val isSelectionMode = selectedEntryUuids.isNotEmpty() || selectedGroupUuids.isNotEmpty()
    val totalSelectedCount = selectedEntryUuids.size + selectedGroupUuids.size
    var lastSelectedCount by remember { mutableIntStateOf(0) }
    if (totalSelectedCount > 0) {
        lastSelectedCount = totalSelectedCount
    }

    fun reloadData() {
        val groupResult = dao.getAllGroupsResult()
        val entryResult = dao.getAllEntriesResult()
        val bookmarkResult = dao.getBookmarkedEntryUuidsResult()
        if (groupResult !is VaultReadResult.Success ||
            entryResult !is VaultReadResult.Success ||
            bookmarkResult !is VaultReadResult.Success
        ) {
            vaultReadError = true
            groups = emptyList()
            entries = emptyList()
            bookmarkedEntryUuids = emptySet()
            return
        }
        groups = groupResult.value
        entries = entryResult.value
        bookmarkedEntryUuids = bookmarkResult.value
        vaultReadError = false
    }

    fun toggleBookmark(entryUuid: String) {
        val currentlyBookmarked = entryUuid in bookmarkedEntryUuids
        if (dao.setEntryBookmarked(entryUuid, !currentlyBookmarked)) {
            bookmarkedEntryUuids = if (currentlyBookmarked) {
                bookmarkedEntryUuids - entryUuid
            } else {
                bookmarkedEntryUuids + entryUuid
            }
        } else {
            Toast.makeText(context, "Could not update favorite", Toast.LENGTH_SHORT).show()
        }
    }

    fun clearSelection() {
        selectedEntryUuids = emptySet()
        selectedGroupUuids = emptySet()
    }

    fun navigateToFolder(targetUuid: String?) {
        clearSelection()
        isFabExpanded = false
        currentGroupUuid = targetUuid
    }

    LaunchedEffect(Unit) {
        reloadData()
    }

    DisposableEffect(dao) {
        val listener = object : SecurityVaultDao.Listener {
            override fun onSecurityVaultDataChanged() {
                mainHandler.post { reloadData() }
            }
        }
        dao.addListener(listener)
        onDispose { dao.removeListener(listener) }
    }

    var currentTickMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            currentTickMs = System.currentTimeMillis()
            delay(1000)
        }
    }

    val groupMap = remember(groups) { groups.associateBy { it.groupUuid } }
    val rootGroup = remember(groups) {
        groups.firstOrNull { it.parentGroupUuid == null } ?: groups.firstOrNull()
    }
    val effectiveGroupUuid = remember(currentGroupUuid, groups, rootGroup) {
        currentGroupUuid?.takeIf { it in groupMap } ?: rootGroup?.groupUuid
    }
    val currentGroup = effectiveGroupUuid?.let { groupMap[it] }
    val breadcrumbs = remember(effectiveGroupUuid, groups) {
        buildVaultBreadcrumbPath(effectiveGroupUuid, groups)
    }

    val visibleFolders = remember(groups, effectiveGroupUuid, isSearchActive) {
        if (isSearchActive || effectiveGroupUuid == null) {
            emptyList()
        } else {
            groups.filter { it.parentGroupUuid == effectiveGroupUuid }
                .sortedBy { it.name.lowercase() }
        }
    }

    val visibleEntries = remember(entries, groups, effectiveGroupUuid, rootGroup, isSearchActive, searchQuery) {
        if (isSearchActive) {
            val query = searchQuery.trim()
            if (query.isEmpty()) {
                entries
            } else {
                entries.filter {
                    it.title.contains(query, ignoreCase = true) ||
                        (it.username?.contains(query, ignoreCase = true) == true) ||
                        (it.urlOrPackage?.contains(query, ignoreCase = true) == true) ||
                        (it.customFieldsJson?.contains(query, ignoreCase = true) == true)
                }
            }
        } else if (effectiveGroupUuid == null) {
            entries
        } else {
            val isViewingRoot = effectiveGroupUuid == rootGroup?.groupUuid
            entries.filter { entry ->
                entry.groupUuid == effectiveGroupUuid ||
                    (isViewingRoot && entry.groupUuid !in groupMap)
            }.sortedBy { it.title.lowercase() }
        }
    }

    val childCountByParent = remember(groups) {
        groups.groupingBy { it.parentGroupUuid }.eachCount()
    }
    val directEntryCountByGroup = remember(entries) {
        entries.groupingBy { it.groupUuid }.eachCount()
    }
    val recursiveEntryCountByGroup = remember(groups, entries) {
        val childrenMap = groups.groupBy { it.parentGroupUuid }
        val cache = HashMap<String, Int>()
        val visiting = HashSet<String>()
        fun countFor(uuid: String): Int {
            cache[uuid]?.let { return it }
            if (!visiting.add(uuid)) return 0
            var total = directEntryCountByGroup[uuid] ?: 0
            for (child in childrenMap[uuid].orEmpty()) {
                total += countFor(child.groupUuid)
            }
            visiting.remove(uuid)
            cache[uuid] = total
            return total
        }
        groups.forEach { countFor(it.groupUuid) }
        cache
    }

    fun handleBackAction() {
        when {
            isFabExpanded -> isFabExpanded = false
            isSelectionMode -> clearSelection()
            isSearchActive -> {
                isSearchActive = false
                searchQuery = ""
                clearSelection()
            }
            currentGroup != null && currentGroup.parentGroupUuid != null -> {
                navigateToFolder(currentGroup.parentGroupUuid)
            }
            else -> onClickBack()
        }
    }

    BackHandler(enabled = isFabExpanded || isSelectionMode || isSearchActive || (currentGroup?.parentGroupUuid != null)) {
        handleBackAction()
    }

    fun toggleEntrySelection(uuid: String) {
        selectedEntryUuids = if (uuid in selectedEntryUuids) {
            selectedEntryUuids - uuid
        } else {
            selectedEntryUuids + uuid
        }
    }

    fun toggleGroupSelection(uuid: String) {
        selectedGroupUuids = if (uuid in selectedGroupUuids) {
            selectedGroupUuids - uuid
        } else {
            selectedGroupUuids + uuid
        }
    }

    fun toggleSelectAllVisible() {
        val visibleFolderIds = visibleFolders.mapTo(HashSet()) { it.groupUuid }
        val visibleEntryIds = visibleEntries.mapTo(HashSet()) { it.entryUuid }
        val allSelected = visibleFolderIds.all { it in selectedGroupUuids } &&
            visibleEntryIds.all { it in selectedEntryUuids }
        if (allSelected) {
            clearSelection()
        } else {
            selectedGroupUuids = selectedGroupUuids + visibleFolderIds
            selectedEntryUuids = selectedEntryUuids + visibleEntryIds
        }
    }

    val renameTarget = if (selectedGroupUuids.size == 1 && selectedEntryUuids.isEmpty()) {
        groupMap[selectedGroupUuids.first()]
    } else null

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top + WindowInsetsSides.Bottom),
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                windowInsets = WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Top
                ),
                navigationIcon = {
                    BackButton { handleBackAction() }
                },
                title = {
                    if (isSearchActive) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .testTag("vault_search_input"),
                            placeholder = {
                                Text(
                                    text = stringResource(R.string.vault_entries_search_hint),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                    } else {
                        Text(
                            text = currentGroup?.name ?: stringResource(R.string.vault_entries_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("vault_toolbar_title")
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            isFabExpanded = false
                            if (isSearchActive) {
                                isSearchActive = false
                                searchQuery = ""
                                clearSelection()
                            } else {
                                clearSelection()
                                isSearchActive = true
                            }
                        },
                        modifier = Modifier.testTag("vault_search_toggle")
                    ) {
                        if (isSearchActive) {
                            CloseIcon(R.string.dialog_close)
                        } else {
                            SearchIcon()
                        }
                    }
                }
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = isSelectionMode,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it }
            ) {
                VaultSelectionBottomBar(
                    selectedCount = lastSelectedCount.coerceAtLeast(1),
                    canRename = renameTarget != null,
                    onClearSelection = { clearSelection() },
                    onSelectAll = { toggleSelectAllVisible() },
                    onRename = { renameTarget?.let { renamingGroup = it } },
                    onMove = { showMoveDialog = true },
                    onDelete = { showDeleteDialog = true }
                )
            }
        },
        floatingActionButton = {
            AnimatedVisibility(
                visible = !isSelectionMode && !vaultReadError,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                VaultSpeedDialFab(
                    isExpanded = isFabExpanded,
                    onToggleExpand = { isFabExpanded = !isFabExpanded },
                    onAddFolder = {
                        isFabExpanded = false
                        showCreateFolderDialog = true
                    },
                    onAddEntry = {
                        isFabExpanded = false
                        onClickAddEntry(effectiveGroupUuid)
                    }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                if (vaultReadError) {
                    Text(
                        text = if (dao.isRecoveryRequired()) {
                            "The previous Security Vault database is missing. This is not an empty vault. Restore from a trusted KDBX backup."
                        } else {
                            "Security Vault storage could not be read. Your data has not been confirmed empty. Do not clear or replace it."
                        },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
                if (!isSearchActive && breadcrumbs.isNotEmpty()) {
                    VaultBreadcrumbBar(
                        breadcrumbs = breadcrumbs,
                        onSelectGroup = { group -> navigateToFolder(group.groupUuid) }
                    )
                }

                if (vaultReadError) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = 72.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Vault entries were not loaded because storage could not be read.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else if (visibleFolders.isEmpty() && visibleEntries.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = 72.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(horizontal = 24.dp)
                        ) {
                            Icon(
                                painter = painterResource(
                                    if (isSearchActive) R.drawable.sym_keyboard_search_lxx else R.drawable.ic_folder
                                ),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.65f),
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(
                                    if (isSearchActive) R.string.vault_entries_search_empty
                                    else R.string.vault_entries_empty_title
                                ),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!isSearchActive) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.vault_entries_empty_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 8.dp, bottom = if (isSelectionMode) 16.dp else 96.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (visibleFolders.isNotEmpty()) {
                            items(visibleFolders, key = { "folder_${it.groupUuid}" }) { folder ->
                                val isSelected = folder.groupUuid in selectedGroupUuids
                                VaultFolderCard(
                                    group = folder,
                                    recursiveEntryCount = recursiveEntryCountByGroup[folder.groupUuid] ?: 0,
                                    childFolderCount = childCountByParent[folder.groupUuid] ?: 0,
                                    isSelectionMode = isSelectionMode,
                                    isSelected = isSelected,
                                    onClick = {
                                        if (isSelectionMode) {
                                            toggleGroupSelection(folder.groupUuid)
                                        } else {
                                            navigateToFolder(folder.groupUuid)
                                        }
                                    },
                                    onLongClick = {
                                        isFabExpanded = false
                                        focusManager.clearFocus()
                                        keyboardController?.hide()
                                        if (!isSelectionMode) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        }
                                        toggleGroupSelection(folder.groupUuid)
                                    }
                                )
                            }
                        }

                        if (visibleFolders.isNotEmpty() && visibleEntries.isNotEmpty()) {
                            item(key = "section_spacer") {
                                Spacer(modifier = Modifier.height(4.dp))
                            }
                        }

                        items(visibleEntries, key = { "entry_${it.entryUuid}" }) { entry ->
                            val isSelected = entry.entryUuid in selectedEntryUuids
                            val pathBadge = if (isSearchActive) {
                                formatVaultGroupPath(entry.groupUuid, groups)
                            } else null

                            VaultEntryItemCard(
                                entry = entry,
                                currentTickMs = currentTickMs,
                                folderPathBadge = pathBadge,
                                isSelectionMode = isSelectionMode,
                                isSelected = isSelected,
                                isBookmarked = entry.entryUuid in bookmarkedEntryUuids,
                                onToggleBookmark = { toggleBookmark(entry.entryUuid) },
                                onClick = {
                                    if (isSelectionMode) {
                                        toggleEntrySelection(entry.entryUuid)
                                    } else {
                                        onClickEditEntry(entry.entryUuid)
                                    }
                                },
                                onLongClick = {
                                    isFabExpanded = false
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    if (!isSelectionMode) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                    toggleEntrySelection(entry.entryUuid)
                                }
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = isFabExpanded && !isSelectionMode,
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.34f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { isFabExpanded = false }
                        .testTag("vault_fab_scrim")
                )
            }
        }
    }

    if (showCreateFolderDialog) {
        val parentLabel = if (breadcrumbs.isNotEmpty()) {
            breadcrumbs.joinToString(" / ") { it.name }
        } else {
            SecurityVaultDao.DEFAULT_ROOT_NAME
        }
        VaultFolderNameDialog(
            title = stringResource(R.string.vault_create_folder_title),
            subtitle = stringResource(R.string.vault_folder_parent_prefix, parentLabel),
            confirmLabel = stringResource(R.string.vault_folder_create_action),
            onDismiss = { showCreateFolderDialog = false },
            onConfirm = { newFolderName ->
                val created = dao.createFolder(newFolderName, effectiveGroupUuid)
                showCreateFolderDialog = false
                if (created != null) {
                    if (currentGroupUuid == null) {
                        currentGroupUuid = created.parentGroupUuid
                    }
                    reloadData()
                    Toast.makeText(
                        context,
                        context.getString(R.string.vault_toast_folder_created, created.name),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }

    renamingGroup?.let { target ->
        VaultFolderNameDialog(
            title = stringResource(R.string.vault_rename_folder_title),
            initialName = target.name,
            confirmLabel = stringResource(R.string.vault_folder_save_action),
            onDismiss = { renamingGroup = null },
            onConfirm = { updatedName ->
                val renamed = dao.renameGroup(target.groupUuid, updatedName)
                renamingGroup = null
                if (renamed) {
                    reloadData()
                    clearSelection()
                    Toast.makeText(context, R.string.vault_toast_folder_renamed, Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    if (showMoveDialog) {
        val folderNodes = remember(groups, entries) {
            buildVaultFolderHierarchy(groups, entries)
        }
        val descendantIds = remember(selectedGroupUuids, groups) {
            dao.getDescendantGroupUuids(selectedGroupUuids, groups)
        }
        val disabledTargetIds = remember(selectedGroupUuids, descendantIds) {
            selectedGroupUuids + descendantIds
        }

        val commonSourceParentUuid = remember(selectedGroupUuids, selectedEntryUuids, groups, entries) {
            val entryParents = selectedEntryUuids.mapNotNull { id ->
                entries.firstOrNull { it.entryUuid == id }?.groupUuid
            }
            val groupParents = selectedGroupUuids.mapNotNull { id ->
                groupMap[id]?.parentGroupUuid
            }
            val combined = (entryParents + groupParents).distinct()
            if (combined.size == 1) combined.first() else null
        }

        val quickMoveUpGroup = remember(commonSourceParentUuid, groupMap) {
            val sourceGroup = commonSourceParentUuid?.let { groupMap[it] }
            sourceGroup?.parentGroupUuid?.let { groupMap[it] }
        }

        VaultFolderPickerDialog(
            title = stringResource(R.string.vault_move_dialog_title, totalSelectedCount),
            folderNodes = folderNodes,
            disabledGroupUuids = disabledTargetIds,
            currentGroupUuid = commonSourceParentUuid,
            quickMoveUpGroup = quickMoveUpGroup,
            onDismiss = { showMoveDialog = false },
            onSelectGroup = { targetGroup ->
                showMoveDialog = false
                if (targetGroup.groupUuid == commonSourceParentUuid) {
                    clearSelection()
                } else {
                    val moved = dao.moveItems(
                        entryUuids = selectedEntryUuids,
                        groupUuids = selectedGroupUuids,
                        targetGroupUuid = targetGroup.groupUuid
                    )
                    if (moved) {
                        reloadData()
                        clearSelection()
                        Toast.makeText(
                            context,
                            context.getString(R.string.vault_toast_moved, targetGroup.name),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        Toast.makeText(context, R.string.vault_toast_move_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    if (showDeleteDialog) {
        val allAffectedGroupIds = remember(selectedGroupUuids, groups) {
            selectedGroupUuids + dao.getDescendantGroupUuids(selectedGroupUuids, groups)
        }
        val totalEntryImpact = remember(selectedEntryUuids, allAffectedGroupIds, entries) {
            val entryIds = selectedEntryUuids.toMutableSet()
            entries.forEach { entry ->
                if (entry.groupUuid in allAffectedGroupIds) {
                    entryIds.add(entry.entryUuid)
                }
            }
            entryIds.size
        }
        val summaryParts = buildList {
            if (allAffectedGroupIds.isNotEmpty()) {
                val n = allAffectedGroupIds.size
                add("$n " + if (n == 1) "folder" else "folders")
            }
            if (totalEntryImpact > 0) {
                add("$totalEntryImpact " + if (totalEntryImpact == 1) "entry" else "entries")
            }
        }.joinToString(" and ").ifEmpty { "$totalSelectedCount item(s)" }

        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.vault_delete_confirm_title),
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(text = stringResource(R.string.vault_delete_confirm_summary, summaryParts))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val expectedDeletedCount = totalSelectedCount
                        val deleted = dao.deleteItems(selectedEntryUuids, selectedGroupUuids)
                        showDeleteDialog = false
                        if (deleted) {
                            reloadData()
                            clearSelection()
                            Toast.makeText(
                                context,
                                context.getString(R.string.vault_toast_deleted, expectedDeletedCount),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("vault_delete_confirm_button")
                ) {
                    Text(stringResource(R.string.vault_cab_delete))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteDialog = false },
                    modifier = Modifier.testTag("vault_delete_cancel_button")
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
            }
        )
    }
}
