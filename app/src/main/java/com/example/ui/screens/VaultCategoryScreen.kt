package com.example.ui.screens

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.data.VaultCategory
import com.example.data.VaultItemEntity
import com.example.security.SafeLaunchResult
import com.example.security.createSafeChooserPickerIntent
import com.example.security.extractPickedUris
import com.example.security.findActivity
import com.example.security.safeLaunchDetailed
import com.example.security.showToastSafe
import com.example.ui.components.GlassCard
import com.example.ui.components.formatFileSize
import com.example.ui.components.formatTimestamp
import com.example.viewmodel.VaultTransferProgress

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultCategoryScreen(
    category: VaultCategory,
    items: List<VaultItemEntity>,
    transferProgress: VaultTransferProgress? = null,
    onCancelTransfer: () -> Unit = {},
    onLoadThumbnail: suspend (VaultItemEntity) -> Bitmap? = { null },
    onBack: () -> Unit,
    onImportUris: (List<Uri>) -> Unit,
    onOpenItem: (VaultItemEntity) -> Unit,
    onUnhideItem: (VaultItemEntity) -> Unit,
    onUnhideItems: (List<VaultItemEntity>) -> Unit = { list -> list.firstOrNull()?.let(onUnhideItem) },
    onSystemPickerStateChanged: (Boolean) -> Unit = {},
    onSoftDeleteItem: (VaultItemEntity) -> Unit,
    onPermanentDeleteItem: (VaultItemEntity) -> Unit
) {
    val context = LocalContext.current
    var searchQuery by remember { mutableStateOf("") }
    var itemToPermDelete by remember { mutableStateOf<VaultItemEntity?>(null) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var isSelectionMode by remember { mutableStateOf(false) }

    // Prune stale IDs if items changed after restore or deletion
    val validIds = remember(items) { items.map { it.id }.toSet() }
    val activeSelectedIds = remember(selectedIds, validIds) { selectedIds intersect validIds }

    val safeMaxPickItems = remember {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            runCatching { android.provider.MediaStore.getPickImagesMaxLimit().coerceIn(2, 100) }
                .getOrDefault(50)
        } else {
            50
        }
    }
    var lastPickerLaunchMs by remember { mutableStateOf(0L) }
    var isPickerInFlight by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    fun deliverPickedUris(uris: List<Uri>) {
        isPickerInFlight = false
        onSystemPickerStateChanged(false)
        val validUris = uris.filter { it != Uri.EMPTY }.distinct()
        if (validUris.isEmpty()) return
        runCatching {
            onImportUris(validUris)
        }.onFailure { err ->
            Log.e("VaultCategoryScreen", "Failed delivering picked URIs", err)
            context.showToastSafe("Could not import selected file(s). Please try again.")
        }
    }

    // All pickers registered unconditionally at top-level composition (zero conditional/tab registration).
    // Zero-permission SAF OpenMultipleDocuments grants deletable document/MediaStore URIs
    // so SmartAi Locker can move & remove hidden photos, videos, audio, and documents from Gallery/storage.
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        deliverPickedUris(uris)
    }

    val visualMediaFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = safeMaxPickItems)
    ) { uris ->
        deliverPickedUris(uris)
    }

    val getContentFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        deliverPickedUris(uris)
    }

    val chooserFallbackLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            deliverPickedUris(extractPickedUris(result.data))
        } else {
            isPickerInFlight = false
            onSystemPickerStateChanged(false)
        }
    }

    // Safety reset if an OEM or Fire OS picker closes without delivering an ActivityResult callback
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && isPickerInFlight) {
                isPickerInFlight = false
                onSystemPickerStateChanged(false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    fun launchImportPicker() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (isPickerInFlight || now - lastPickerLaunchMs < 500L) {
            Log.d("VaultCategoryScreen", "Debounced/in-flight '+' click ignored")
            return
        }
        val hostActivity = context.findActivity()
        if (hostActivity == null || hostActivity.isFinishing || hostActivity.isDestroyed) {
            Log.w("VaultCategoryScreen", "Ignored '+' click without an active host Activity")
            context.showToastSafe("Please reopen SmartAi Locker and try again.")
            return
        }
        lastPickerLaunchMs = now
        isPickerInFlight = true
        onSystemPickerStateChanged(true)
        var launched = false
        var sawNotFound = false
        var lastNonNotFoundError: SafeLaunchResult? = null

        fun recordOutcome(result: SafeLaunchResult): Boolean {
            return when (result) {
                is SafeLaunchResult.Launched -> true
                is SafeLaunchResult.NotFound -> {
                    sawNotFound = true
                    false
                }
                else -> {
                    lastNonNotFoundError = result
                    false
                }
            }
        }

        try {
            val mimeFilters = when (category) {
                VaultCategory.PHOTOS -> arrayOf("image/*")
                VaultCategory.VIDEOS -> arrayOf("video/*")
                VaultCategory.AUDIO -> arrayOf("audio/*")
                VaultCategory.DOCUMENTS -> arrayOf("*/*")
            }

            launched = recordOutcome(
                documentPickerLauncher.safeLaunchDetailed(
                    context = hostActivity,
                    input = mimeFilters,
                    tag = "VaultImportPrimary"
                )
            )

            if (!launched && category != VaultCategory.DOCUMENTS) {
                launched = recordOutcome(
                    documentPickerLauncher.safeLaunchDetailed(
                        context = hostActivity,
                        input = arrayOf("*/*"),
                        tag = "VaultImportWildcardFallback"
                    )
                )
            }

            if (!launched) {
                val fallbackResult = when (category) {
                    VaultCategory.PHOTOS -> visualMediaFallbackLauncher.safeLaunchDetailed(
                        context = hostActivity,
                        input = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        tag = "VaultImportPhotoPicker"
                    )
                    VaultCategory.VIDEOS -> visualMediaFallbackLauncher.safeLaunchDetailed(
                        context = hostActivity,
                        input = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
                        tag = "VaultImportVideoPicker"
                    )
                    VaultCategory.AUDIO -> getContentFallbackLauncher.safeLaunchDetailed(
                        context = hostActivity,
                        input = "audio/*",
                        tag = "VaultImportAudioContent"
                    )
                    VaultCategory.DOCUMENTS -> getContentFallbackLauncher.safeLaunchDetailed(
                        context = hostActivity,
                        input = "*/*",
                        tag = "VaultImportDocContent"
                    )
                }
                launched = recordOutcome(fallbackResult)
            }

            if (!launched && category != VaultCategory.DOCUMENTS) {
                launched = recordOutcome(
                    getContentFallbackLauncher.safeLaunchDetailed(
                        context = hostActivity,
                        input = "*/*",
                        tag = "VaultImportFinalFallback"
                    )
                )
            }

            if (!launched) {
                val chooserMime = when (category) {
                    VaultCategory.PHOTOS -> "image/*"
                    VaultCategory.VIDEOS -> "video/*"
                    VaultCategory.AUDIO -> "audio/*"
                    VaultCategory.DOCUMENTS -> "*/*"
                }
                launched = recordOutcome(
                    chooserFallbackLauncher.safeLaunchDetailed(
                        context = hostActivity,
                        input = createSafeChooserPickerIntent(
                            mimeType = chooserMime,
                            allowMultiple = true,
                            chooserTitle = "Select ${category.title}"
                        ),
                        tag = "VaultImportChooserFallback"
                    )
                )
            }
        } catch (t: Throwable) {
            Log.e("VaultCategoryScreen", "Unexpected error launching '+' picker", t)
            lastNonNotFoundError = SafeLaunchResult.Failed(t)
            launched = false
        } finally {
            if (!launched) {
                isPickerInFlight = false
                onSystemPickerStateChanged(false)
                val userMessage = when (val err = lastNonNotFoundError) {
                    is SafeLaunchResult.InvalidArgument ->
                        "Picker launch failed due to an invalid request (${err.cause.localizedMessage ?: "system compatibility issue"}). Please update or restart the app and retry."
                    is SafeLaunchResult.SecurityDenied ->
                        "System denied access while opening the file picker. Check app permissions and try again."
                    is SafeLaunchResult.InvalidState ->
                        "File picker is not ready right now (${err.reason}). Please reopen SmartAi Locker and try again."
                    is SafeLaunchResult.Failed ->
                        "Unexpected error opening picker: ${err.cause.localizedMessage ?: err.cause.javaClass.simpleName}. Please retry."
                    is SafeLaunchResult.NotFound, null ->
                        if (sawNotFound) {
                            "No compatible file or media picker found on this device."
                        } else {
                            "Unable to open file picker right now. Please try again."
                        }
                    is SafeLaunchResult.Launched -> null
                }
                if (!userMessage.isNullOrBlank()) {
                    context.showToastSafe(userMessage)
                }
            }
        }
    }

    val filtered = remember(items, searchQuery) {
        if (searchQuery.isBlank()) items
        else items.filter {
            it.originalName.contains(searchQuery, ignoreCase = true) ||
                it.aiCategoryTag.contains(searchQuery, ignoreCase = true)
        }
    }

    fun toggleSelection(id: String) {
        selectedIds = if (activeSelectedIds.contains(id)) {
            activeSelectedIds - id
        } else {
            activeSelectedIds + id
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = if (isSelectionMode) "${activeSelectedIds.size} Selected" else category.title,
                            style = MaterialTheme.typography.titleLarge
                        )
                        Text(
                            text = if (isSelectionMode) "Tap items to select for batch Unhide" else category.supportedFormats,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            if (isSelectionMode) {
                                isSelectionMode = false
                                selectedIds = emptySet()
                            } else {
                                onBack()
                            }
                        },
                        modifier = Modifier.testTag("category_back_button")
                    ) {
                        Icon(
                            imageVector = if (isSelectionMode) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (isSelectionMode) "Exit selection mode" else "Back"
                        )
                    }
                },
                actions = {
                    if (filtered.isNotEmpty()) {
                        if (isSelectionMode) {
                            IconButton(
                                onClick = {
                                    val allFilteredIds = filtered.map { it.id }.toSet()
                                    selectedIds = if (activeSelectedIds.size == allFilteredIds.size) {
                                        emptySet()
                                    } else {
                                        allFilteredIds
                                    }
                                },
                                modifier = Modifier.testTag("select_all_vault_items_button")
                            ) {
                                Icon(Icons.Default.SelectAll, contentDescription = "Select all")
                            }
                        } else {
                            IconButton(
                                onClick = { isSelectionMode = true },
                                modifier = Modifier.testTag("toggle_multi_select_button")
                            ) {
                                Icon(Icons.Default.CheckBoxOutlineBlank, contentDescription = "Select multiple files")
                            }
                        }
                    }
                }
            )
        },
        floatingActionButton = {
            if (!isSelectionMode) {
                FloatingActionButton(
                    onClick = { launchImportPicker() },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.testTag("vault_import_fab")
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Import & Hide Files")
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search encrypted ${category.title.lowercase()}...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            )

            if (isSelectionMode) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${activeSelectedIds.size} of ${filtered.size} selected",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val chosen = filtered.filter { activeSelectedIds.contains(it.id) }
                                    if (chosen.isNotEmpty()) {
                                        onUnhideItems(chosen)
                                        isSelectionMode = false
                                        selectedIds = emptySet()
                                    }
                                },
                                enabled = activeSelectedIds.isNotEmpty(),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("batch_unhide_button")
                            ) {
                                Icon(Icons.Default.LockOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Unhide Selected")
                            }
                        }
                    }
                }
            }

            transferProgress?.let { progress ->
                VaultTransferProgressBanner(
                    progress = progress,
                    onCancel = onCancelTransfer
                )
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.img_empty_vault_1795246391687),
                            contentDescription = "Empty encrypted vault",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(width = 210.dp, height = 156.dp)
                                .clip(RoundedCornerShape(22.dp))
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "No Hidden ${category.title} Yet",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Tap + below to encrypt and move files from Gallery/storage into your private AES-256 vault.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(top = 6.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(filtered, key = { it.id }) { item ->
                        val isSelected = activeSelectedIds.contains(item.id)
                        VaultFileCard(
                            category = category,
                            item = item,
                            selectionMode = isSelectionMode,
                            selected = isSelected,
                            onLoadThumbnail = onLoadThumbnail,
                            onClick = {
                                if (isSelectionMode) toggleSelection(item.id) else onOpenItem(item)
                            },
                            onLongClick = {
                                isSelectionMode = true
                                toggleSelection(item.id)
                            },
                            onUnhide = { onUnhideItem(item) },
                            onSoftDelete = { onSoftDeleteItem(item) },
                            onRequestPermanentDelete = { itemToPermDelete = item }
                        )
                    }
                }
            }
        }
    }

    itemToPermDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { itemToPermDelete = null },
            title = { Text("Permanently Erase File?") },
            text = {
                Text(
                    "This will irreversibly wipe \"${target.originalName}\" from both SmartAi Locker and internal storage. You cannot undo this action."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onPermanentDeleteItem(target)
                        itemToPermDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Erase Forever")
                }
            },
            dismissButton = {
                TextButton(onClick = { itemToPermDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun VaultTransferProgressBanner(
    progress: VaultTransferProgress,
    onCancel: () -> Unit
) {
    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("vault_transfer_progress_banner"),
        highlightBorder = true
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${progress.operationLabel} (${progress.currentFileIndex}/${progress.totalFiles})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = progress.currentFileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (progress.canCancel) {
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("vault_transfer_cancel_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Cancel transfer")
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        if (progress.fraction != null) {
            LinearProgressIndicator(
                progress = { progress.fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultFileCard(
    category: VaultCategory,
    item: VaultItemEntity,
    selectionMode: Boolean,
    selected: Boolean,
    onLoadThumbnail: suspend (VaultItemEntity) -> Bitmap?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onUnhide: () -> Unit,
    onSoftDelete: () -> Unit,
    onRequestPermanentDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    val icon = when (category) {
        VaultCategory.PHOTOS -> Icons.Default.Photo
        VaultCategory.VIDEOS -> Icons.Default.VideoFile
        VaultCategory.AUDIO -> Icons.Default.AudioFile
        VaultCategory.DOCUMENTS -> Icons.Default.Description
    }

    val thumbnail by produceState<Bitmap?>(initialValue = null, key1 = item.id) {
        if (category == VaultCategory.PHOTOS || category == VaultCategory.VIDEOS) {
            value = onLoadThumbnail(item)
        }
    }

    GlassCard(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            ),
        highlightBorder = selected
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectionMode) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onClick() },
                    modifier = Modifier.testTag("select_item_${item.id}")
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumbnail
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.originalName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.originalName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${formatFileSize(item.sizeBytes)} • ${formatTimestamp(item.importedAt)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = item.aiCategoryTag,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            if (!selectionMode) {
                // Direct one-tap Unhide / Restore button
                IconButton(
                    onClick = onUnhide,
                    modifier = Modifier.testTag("unhide_item_${item.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.LockOpen,
                        contentDescription = "Unhide & Restore ${item.originalName}",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Default.MoreVert, contentDescription = "File options")
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Unhide & Restore to Device") },
                            leadingIcon = { Icon(Icons.Default.LockOpen, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onUnhide()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Move to Trash (Soft Delete)") },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onSoftDelete()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Delete Permanently", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.DeleteForever,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onRequestPermanentDelete()
                            }
                        )
                    }
                }
            } else {
                Icon(
                    imageVector = if (selected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
